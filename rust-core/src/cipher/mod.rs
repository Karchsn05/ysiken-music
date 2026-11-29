//! YouTube cipher deobfuscation — sıfır-kopya bayt taraması (FAZ 2).
//!
//! Kotlin `CipherResolver`'ın Regex + mini yorumlayıcı sözleşmelerinin
//! (`DECIPHER_CALLER`, `HELPER_OBJECT_REGEX`, `FUNCTION_MEMBER_REGEX`,
//! `STS_REGEX`, `TRANSFORM_CALL`) `&[u8]` üzerinde `memchr` hızlandırmalı
//! karşılığı. 3.5-4.5 MB'lık minifiye base.js'de JVM Regex'inin ürettiği
//! onlarca MB geçici String/MatchResult yerine: sıfır String tahsisatı,
//! ~1-3 ms tarama. Herhangi bir sapmada boş ops döner — Kotlin tarafı
//! şeffaf biçimde kendi Regex hattına düşer.
//!
//! Anlamsızlık: Kotlin `Regex.find` soldan-sağa ilk eşleşmeyi alır;
//! buradaki tarayıcılar da soldan-sağa ilk geçerli yapıyı kilitler.

use memchr::memmem;

/// Kotlin `Op` karşılığı.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum CipherOp {
    Reverse,
    Slice(i32),
    Swap(i32),
}

/// Native'e kutulanıp handle (jlong) olarak Kotlin'e taşınan çözümlenmiş
/// player script. 4 MB base.js TUTULMAZ — yalnız sts + küçük ops listesi.
#[derive(Clone, Debug)]
pub struct NativePlayerScript {
    /// Yanlış handle kullanımına karşı koruma (UAF/double-free panik panzehiri).
    pub magic: u64,
    pub sts: Option<i32>,
    pub ops: Vec<CipherOp>,
    pub n_ops: Vec<CipherOp>,
}

pub const SCRIPT_MAGIC: u64 = 0x5953_4B4E_4349_5054; // "YSKNCIPT"

/// "En son parse edilen script" cache'idir: JNI hattında `parse_player_script`
/// (Kotlin nativeParsePlayerScript) yazar, `deobfuscate_n(0, ...)` fallback'i
/// okur. Üretimde parse ve deobfuscate çağrıları farklı thread'lerden
/// gelebileceğinden süreç-geneli RwLock'tur — cfg(not(test)) yolu birebir
/// korunur. Test build'inde ise thread-local'dır (cargo test koşucusu her
/// #[test]'i kendi thread'inde koşutur): küresel cache döneminde paralel
/// testlerin parse'ları birbirinin fallback okumasını eziyordu
/// (M1-NATIVE-TESTISO: "abc123token" -> "kot321cba" yarışı); artık her test
/// yalnız kendi thread'inin cache'ini görür.
#[cfg(not(test))]
static LATEST_SCRIPT: parking_lot::RwLock<Option<std::sync::Arc<NativePlayerScript>>> =
    parking_lot::RwLock::new(None);

#[cfg(test)]
std::thread_local! {
    static LATEST_SCRIPT: std::cell::RefCell<Option<std::sync::Arc<NativePlayerScript>>> =
        std::cell::RefCell::new(None);
}

/// Cache yazması — cfg'ye göre küresel (üretim) veya thread-local (test).
#[cfg(not(test))]
fn store_latest_script(script: std::sync::Arc<NativePlayerScript>) {
    *LATEST_SCRIPT.write() = Some(script);
}

#[cfg(test)]
fn store_latest_script(script: std::sync::Arc<NativePlayerScript>) {
    LATEST_SCRIPT.with(|slot| *slot.borrow_mut() = Some(script));
}

/// Cache okuması — cfg'ye göre küresel (üretim) veya thread-local (test).
#[cfg(not(test))]
fn load_latest_script() -> Option<std::sync::Arc<NativePlayerScript>> {
    LATEST_SCRIPT.read().clone()
}

#[cfg(test)]
fn load_latest_script() -> Option<std::sync::Arc<NativePlayerScript>> {
    LATEST_SCRIPT.with(|slot| slot.borrow().clone())
}

/// base.js baytlarını ayrıştırır. Kotlin `loadPlayerScript` gibi ASLA
/// patlamaz: eksik/yabancı yapı → ops boş, sts müstakil taranır.
pub fn parse_player_script(js: &[u8]) -> NativePlayerScript {
    let script = NativePlayerScript {
        magic: SCRIPT_MAGIC,
        sts: parse_sts(js),
        ops: extract_ops(js),
        n_ops: extract_n_ops(js),
    };
    store_latest_script(std::sync::Arc::new(script.clone()));
    script
}

pub mod registry;

/// Deobfuscates YouTube 'n' parameter using n_ops extracted from base.js.
/// If n_ops is empty or transform fails, safely falls back to original scrambled_n
/// without corrupting it (avoiding YouTube CDN HTTP 403 or 50 KB/s rate throttling).
pub fn deobfuscate_n(script_ptr: i64, scrambled_n: &str) -> Option<String> {
    if scrambled_n.is_empty() {
        return Some(String::new());
    }
    let script = if script_ptr > 0 {
        validate_script_ptr(script_ptr)
    } else {
        None
    }
    .or_else(load_latest_script);

    if let Some(script) = script {
        if !script.n_ops.is_empty() {
            let units: Vec<u16> = scrambled_n.encode_utf16().collect();
            let applied = apply_ops(units, &script.n_ops);
            if let Ok(res) = String::from_utf16(&applied) {
                return Some(res);
            }
        }
    }
    Some(scrambled_n.to_string())
}

pub fn validate_script_ptr(ptr: i64) -> Option<std::sync::Arc<NativePlayerScript>> {
    registry::get_script(ptr)
}

/// Kotlin applyOps — UTF-16 kod birimleri üzerinde (String.toCharArray ile
/// birebir; astral karakterlerde bile Kotlin davranışıyla örtüşür).
pub fn apply_ops(mut chars: Vec<u16>, ops: &[CipherOp]) -> Vec<u16> {
    for op in ops {
        match op {
            CipherOp::Reverse => chars.reverse(),
            CipherOp::Slice(index) => {
                // Kotlin copyOfRange(index, size) geçerli aralıkta birebir;
                // geçersiz indeks Kotlin'de istisna atardı, burada kelepçelenir.
                let idx = if *index <= 0 {
                    0
                } else {
                    (*index as usize).min(chars.len())
                };
                chars = chars[idx..].to_vec();
            }
            CipherOp::Swap(index) => {
                if !chars.is_empty() {
                    // JS/Kotlin % işaret-koruyan; gerçek YT argümanları daima
                    // pozitif — negatifte panik yerine emin modulo kullanılır.
                    let pos = (*index as i64).rem_euclid(chars.len() as i64) as usize;
                    chars.swap(0, pos);
                }
            }
        }
    }
    chars
}

// ---------------------------------------------------------------------------
// STS: Kotlin `["']?STS["']?\s*[:=]\s*"?(\d{5,})"?` — findAll + ilk Int'e
// dönüşen grup. Soldan-sağa tüm "STS" örnekleri taranır.
// ---------------------------------------------------------------------------

fn parse_sts(js: &[u8]) -> Option<i32> {
    let mut from = 0usize;
    while from < js.len() {
        let rel = memmem::find(&js[from..], b"STS")?;
        let idx = from + rel;
        from = idx + 3;

        let mut p = idx + 3;
        if p < js.len() && (js[p] == b'\'' || js[p] == b'"') {
            p += 1;
        }
        p = skip_ws(js, p);
        if p >= js.len() || (js[p] != b':' && js[p] != b'=') {
            continue;
        }
        p = skip_ws(js, p + 1);
        if p < js.len() && js[p] == b'"' {
            p += 1;
        }
        let start = p;
        while p < js.len() && js[p].is_ascii_digit() {
            p += 1;
        }
        if p - start >= 5 {
            if let Ok(text) = std::str::from_utf8(&js[start..p]) {
                if let Ok(v) = text.parse::<i32>() {
                    return Some(v);
                }
            }
        }
    }
    None
}

// ---------------------------------------------------------------------------
// DECIPHER_CALLER & N_CALLER: `Xf=function(a){a=a.split("");...;return a.join("")}`
// Ankraj: `.split("")` (minifiye JS'te nadir); her örnek için baş/gövde/
// kuyruk sözleşmesi Kotlin regexiyle aynı sırada doğrulanır.
// ---------------------------------------------------------------------------

#[inline]
fn is_ident(b: u8) -> bool {
    b.is_ascii_alphanumeric() || b == b'$' || b == b'_'
}

#[inline]
fn skip_ws(js: &[u8], mut p: usize) -> usize {
    while p < js.len() && js[p].is_ascii_whitespace() {
        p += 1;
    }
    p
}

#[inline]
fn skip_ws_back(js: &[u8], mut p: usize) -> usize {
    while p > 0 && js[p - 1].is_ascii_whitespace() {
        p -= 1;
    }
    p
}

/// pos'tan geriye tanımlayıcı tarar (minifiye JS için alt çizgi ve geniş aralık destekli).
/// Dönen aralık js[start..pos].
fn scan_ident_back(js: &[u8], pos: usize) -> Option<(usize, usize)> {
    let mut start = pos;
    while start > 0 && is_ident(js[start - 1]) {
        start -= 1;
    }
    let len = pos - start;
    if (1..=32).contains(&len) {
        Some((start, pos))
    } else {
        None
    }
}

/// pos'tan ileriye tanımlayıcı tarar. Dönen aralık js[pos..end].
fn scan_ident_fwd(js: &[u8], pos: usize) -> Option<(usize, usize)> {
    let mut end = pos;
    while end < js.len() && is_ident(js[end]) {
        end += 1;
    }
    let len = end - pos;
    if (1..=32).contains(&len) {
        Some((pos, end))
    } else {
        None
    }
}

struct DecipherCaller {
    /// Yardımcı nesne adı (örn. Xf), aralık js[x_start..x_end].
    helper_name: (usize, usize),
    /// `a=a.split("");` sonrası gövde aralığı (Kotlin groupValues[3]).
    body: (usize, usize),
}

fn find_all_callers(js: &[u8]) -> Vec<DecipherCaller> {
    const ANCHOR: &[u8] = b".split(\"\")";
    let mut callers = Vec::new();
    let mut from = 0usize;
    while from < js.len() {
        let rel = match memmem::find(&js[from..], ANCHOR) {
            Some(r) => r,
            None => break,
        };
        let anchor = from + rel;
        from = anchor + 1;

        // `\2\.split` — ankraj öncesi alıcı tanımlayıcı (Y)
        let y = match scan_ident_back(js, anchor) {
            Some(y) => y,
            None => continue,
        };
        let y_bytes = &js[y.0..y.1];

        // `\s*;` — split kapanışından sonra noktalı virgül
        let p = skip_ws(js, anchor + ANCHOR.len());
        if p >= js.len() || js[p] != b';' {
            continue;
        }
        let body_start = p + 1;

        // Baş: `\{\s*(?:var\s+)?([A-Za-z0-9$]+)\s*=\s*\2\.split`
        let mut q = skip_ws_back(js, y.0);
        if q == 0 || js[q - 1] != b'=' {
            continue;
        }
        q = skip_ws_back(js, q - 1);
        let lhs = match scan_ident_back(js, q) {
            Some(x) => x,
            None => continue,
        };
        let join_bytes = &js[lhs.0..lhs.1];

        q = skip_ws_back(js, lhs.0);
        // Optional "var " before lhs
        if q >= 3 && &js[q - 3..q] == b"var" && (q == 3 || !is_ident(js[q - 4])) {
            q = skip_ws_back(js, q - 3);
        }
        if q == 0 || js[q - 1] != b'{' {
            continue;
        }

        // `function\(\s*param\s*\)\s*\{` — parametre Y ile aynı olmalı
        q = skip_ws_back(js, q - 1);
        if q == 0 || js[q - 1] != b')' {
            continue;
        }
        q = skip_ws_back(js, q - 1);
        let param = match scan_ident_back(js, q) {
            Some(x) if js[x.0..x.1] == *y_bytes => x,
            _ => continue,
        };
        q = skip_ws_back(js, param.0);
        if q == 0 || js[q - 1] != b'(' {
            continue;
        }
        q = skip_ws_back(js, q - 1);
        if q < 8 || &js[q - 8..q] != b"function" {
            continue;
        }

        // `\b([A-Za-z0-9$]{1,32})\s*=\s*function`
        q = skip_ws_back(js, q - 8);
        if q == 0 || js[q - 1] != b'=' {
            continue;
        }
        q = skip_ws_back(js, q - 1);
        let fname = match scan_ident_back(js, q) {
            Some(x) => x,
            None => continue,
        };

        // Gövde bitişi: `return\s+join_bytes\.join\(\s*""\s*\)\s*\}`
        let scan_end = (body_start + 800).min(js.len());
        if body_start + 5 >= scan_end {
            continue;
        }
        let mut caller_body: Option<(usize, usize)> = None;
        let mut search_from = body_start + 5;
        while search_from < scan_end {
            let rel = match memmem::find(&js[search_from..scan_end], b"return") {
                Some(r) => r,
                None => break,
            };
            let rpos = search_from + rel;
            search_from = rpos + 6;
            if join_tail_matches(js, rpos, join_bytes) {
                caller_body = Some((body_start, rpos));
                break;
            }
        }
        let body = match caller_body {
            Some(b) => b,
            None => continue,
        };

        callers.push(DecipherCaller {
            helper_name: fname,
            body,
        });
    }
    callers
}

fn find_decipher_caller(js: &[u8]) -> Option<DecipherCaller> {
    find_all_callers(js).into_iter().next()
}

fn find_n_func_name_near_get(js: &[u8]) -> Option<Vec<u8>> {
    const PATTERNS: &[&[u8]] = &[b".get(\"n\")", b".get('n')", b"[\"n\"]", b"['n']"];
    for pat in PATTERNS {
        let mut from = 0usize;
        while from < js.len() {
            let rel = match memmem::find(&js[from..], pat) {
                Some(r) => r,
                None => break,
            };
            let pos = from + rel + pat.len();
            from = pos;

            let limit = (pos + 120).min(js.len());
            let window = &js[pos..limit];
            let mut i = 0;
            while i < window.len() {
                if window[i] == b'"' || window[i] == b'\'' {
                    let quote = window[i];
                    i += 1;
                    while i < window.len() && window[i] != quote {
                        if window[i] == b'\\' && i + 1 < window.len() {
                            i += 2;
                        } else {
                            i += 1;
                        }
                    }
                    if i < window.len() {
                        i += 1;
                    }
                } else if is_ident(window[i]) {
                    let start = i;
                    while i < window.len() && is_ident(window[i]) {
                        i += 1;
                    }
                    let candidate = &window[start..i];
                    let is_method_on_obj = start > 0 && window[start - 1] == b'.';
                    if !is_method_on_obj
                        && candidate != b"var"
                        && candidate != b"let"
                        && candidate != b"const"
                        && candidate != b"if"
                        && candidate != b"return"
                        && candidate != b"null"
                        && candidate != b"undefined"
                        && candidate != b"set"
                        && candidate != b"get"
                    {
                        let mut next_p = i;
                        while next_p < window.len() && window[next_p].is_ascii_whitespace() {
                            next_p += 1;
                        }
                        if next_p < window.len()
                            && (window[next_p] == b'(' || window[next_p] == b'[')
                        {
                            return Some(candidate.to_vec());
                        }
                    }
                } else {
                    i += 1;
                }
            }
        }
    }
    None
}

fn find_n_caller(js: &[u8], decipher_caller: Option<&DecipherCaller>) -> Option<DecipherCaller> {
    let all = find_all_callers(js);
    if all.is_empty() {
        return None;
    }

    if let Some(ref name) = find_n_func_name_near_get(js) {
        for caller in &all {
            if &js[caller.helper_name.0..caller.helper_name.1] == name.as_slice() {
                return Some(DecipherCaller {
                    helper_name: caller.helper_name,
                    body: caller.body,
                });
            }
        }
    }

    let decipher_name = decipher_caller.map(|c| &js[c.helper_name.0..c.helper_name.1]);
    for caller in all {
        let name = &js[caller.helper_name.0..caller.helper_name.1];
        if Some(name) != decipher_name {
            return Some(caller);
        }
    }
    None
}

/// `return\s+Y\.join\(\s*""\s*\)\s*\}` kuyruk sözleşmesi.
fn join_tail_matches(js: &[u8], rpos: usize, y_bytes: &[u8]) -> bool {
    let mut p = rpos + 6; // "return" sonrası
    let ws_start = p;
    p = skip_ws(js, p);
    if p == ws_start || p >= js.len() {
        return false; // `\s+` en az bir boşluk ister
    }
    if js.len() - p < y_bytes.len() || &js[p..p + y_bytes.len()] != y_bytes {
        return false;
    }
    p += y_bytes.len();
    if p >= js.len() || js[p] != b'.' {
        return false;
    }
    p = skip_ws(js, p + 1);
    if js.len() - p < 4 || &js[p..p + 4] != b"join" {
        return false;
    }
    p = skip_ws(js, p + 4);
    if p >= js.len() || js[p] != b'(' {
        return false;
    }
    p = skip_ws(js, p + 1);
    if js.len() - p < 2 || &js[p..p + 2] != b"\"\"" {
        return false;
    }
    p = skip_ws(js, p + 2);
    if p >= js.len() || js[p] != b')' {
        return false;
    }
    p = skip_ws(js, p + 1);
    p < js.len() && js[p] == b'}'
}

// ---------------------------------------------------------------------------
// HELPER_OBJECT: `var\s+X\s*=\s*{(.*?)}\s*;` — ilk `}`+`;` ile biter.
// ---------------------------------------------------------------------------

fn find_helper_object(js: &[u8], name: &[u8]) -> Option<(usize, usize)> {
    let mut from = 0usize;
    while from < js.len() {
        let rel = memmem::find(&js[from..], b"var")?;
        let vpos = from + rel;
        from = vpos + 3;

        // `var\s+` en az bir boşluk ister
        let mut p = vpos + 3;
        if p >= js.len() || !js[p].is_ascii_whitespace() {
            continue;
        }
        p = skip_ws(js, p);
        let name_span = match scan_ident_fwd(js, p) {
            Some(x) => x,
            None => continue,
        };
        if js[name_span.0..name_span.1] != *name {
            continue;
        }
        p = skip_ws(js, name_span.1);
        if p >= js.len() || js[p] != b'=' {
            continue;
        }
        p = skip_ws(js, p + 1);
        if p >= js.len() || js[p] != b'{' {
            continue;
        }
        let body_start = p + 1;
        let mut q = body_start;
        while q < js.len() {
            if js[q] == b'}' {
                let mut r = q + 1;
                while r < js.len() && js[r].is_ascii_whitespace() {
                    r += 1;
                }
                if r < js.len() && js[r] == b';' {
                    return Some((body_start, q));
                }
            }
            q += 1;
        }
        // `};` bulunamadı — Kotlin regex'i bir sonraki `var` örneğine kayardı
    }
    None
}

// ---------------------------------------------------------------------------
// FUNCTION_MEMBER: `([A-Za-z0-9$]{1,4})\s*:\s*function\s*\(([^)]*)\)\s*{(.{0,300}?)}`
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Kind {
    Reverse,
    Slice,
    Swap,
}

/// Üye adı → transform türü eşlemesi. Bilinmeyen transform gövdesi → None
/// (Kotlin extractOps'un tüm listeyi boşaltması gibi).
fn parse_member_kinds(body: &[u8]) -> Option<Vec<(Vec<u8>, Kind)>> {
    let mut kinds: Vec<(Vec<u8>, Kind)> = Vec::new();
    let mut from = 0usize;
    while from < body.len() {
        // Tarama tükenmesi normal sondur (Kotlin findAll gibi); None yalnız
        // bilinmeyen transform gövdesinde döner.
        let rel = match memmem::find(&body[from..], b"function") {
            Some(r) => r,
            None => break,
        };
        let fpos = from + rel;
        from = fpos + 8;

        // `\s*:\s*` + 1-4'lük üye adı
        let mut p = skip_ws_back(body, fpos);
        if p == 0 || body[p - 1] != b':' {
            continue;
        }
        p = skip_ws_back(body, p - 1);
        let mname = match scan_ident_back(body, p) {
            Some(x) => x,
            None => continue,
        };

        // `function\s*\(` — "function" üzerindeyiz; sonrasına bak
        let mut q = skip_ws(body, fpos + 8);
        if q >= body.len() || body[q] != b'(' {
            continue;
        }
        q += 1;
        // `[^)]*` — ilk ')' e kadar parametreler
        while q < body.len() && body[q] != b')' {
            q += 1;
        }
        if q >= body.len() {
            continue;
        }
        q = skip_ws(body, q + 1);
        if q >= body.len() || body[q] != b'{' {
            continue;
        }
        q += 1;
        // `(.{0,300}?)}` — ilk '}' (en fazla 300 bayt gövde)
        let member_body_start = q;
        let mut member_end = None;
        while q < body.len() && q - member_body_start <= 300 {
            if body[q] == b'}' {
                member_end = Some(q);
                break;
            }
            q += 1;
        }
        let member_body = match member_end {
            Some(e) => &body[member_body_start..e],
            None => continue,
        };

        // Kotlin sırası: reverse → splice → %
        let kind = if contains(member_body, b"reverse") {
            Kind::Reverse
        } else if contains(member_body, b"splice") {
            Kind::Slice
        } else if contains(member_body, b"%") {
            Kind::Swap
        } else {
            return None; // bilinmeyen transform → tümü iptal (Kotlin emptyList)
        };
        // Kotlin mutableMapOf: aynı ad son yazılanla ezilir → arama sondan yapılır
        kinds.push((body[mname.0..mname.1].to_vec(), kind));
    }
    Some(kinds)
}

#[inline]
fn contains(haystack: &[u8], needle: &[u8]) -> bool {
    memmem::find(haystack, needle).is_some()
}

// ---------------------------------------------------------------------------
// TRANSFORM_CALL: `[A-Za-z0-9$]{1,4}\.([A-Za-z0-9$]{1,4})\(\s*\w{1,4}\s*,\s*(\d+)\s*\)`
// ---------------------------------------------------------------------------

fn parse_transform_calls(caller_body: &[u8], kinds: &[(Vec<u8>, Kind)]) -> Option<Vec<CipherOp>> {
    let mut ops = Vec::new();
    for i in 0..caller_body.len() {
        if caller_body[i] != b'.' {
            continue;
        }
        // Nokta öncesi en az 1 tanımlayıcı bayt (Kotlin regex'inin
        // `[A-Za-z0-9$]{1,4}\.`'i soldan eşleşmesiyle aynı etki)
        if i == 0 || !is_ident(caller_body[i - 1]) {
            continue;
        }
        let method = match scan_ident_fwd(caller_body, i + 1) {
            Some(x) => x,
            None => continue,
        };
        let mut p = skip_ws(caller_body, method.1);
        if p >= caller_body.len() || caller_body[p] != b'(' {
            continue;
        }
        p = skip_ws(caller_body, p + 1);
        let stream = match scan_ident_fwd(caller_body, p) {
            Some(x) => x,
            None => continue,
        };
        p = skip_ws(caller_body, stream.1);
        let arg = if p < caller_body.len() && caller_body[p] == b',' {
            p = skip_ws(caller_body, p + 1);
            let digits_start = p;
            while p < caller_body.len() && caller_body[p].is_ascii_digit() {
                p += 1;
            }
            if p == digits_start {
                continue;
            }
            let parsed_arg = std::str::from_utf8(&caller_body[digits_start..p])
                .ok()?
                .parse::<i32>()
                .ok()?;
            p = skip_ws(caller_body, p);
            Some(parsed_arg)
        } else {
            None
        };
        if p >= caller_body.len() || caller_body[p] != b')' {
            continue;
        }

        let kind = {
            // Son yazılan kazanır (mutableMapOf ezme anlamsızlığı)
            let mut found = None;
            for (name, k) in kinds.iter().rev() {
                if name.as_slice() == &caller_body[method.0..method.1] {
                    found = Some(*k);
                    break;
                }
            }
            found?
        };
        ops.push(match kind {
            Kind::Reverse => CipherOp::Reverse,
            Kind::Slice => CipherOp::Slice(arg?),
            Kind::Swap => CipherOp::Swap(arg?),
        });
    }
    Some(ops)
}

fn extract_ops_from_caller(js: &[u8], caller: &DecipherCaller) -> Vec<CipherOp> {
    let helper_body = match find_helper_object(js, &js[caller.helper_name.0..caller.helper_name.1]) {
        Some(h) => h,
        None => return Vec::new(),
    };
    let kinds = match parse_member_kinds(&js[helper_body.0..helper_body.1]) {
        Some(k) => k,
        None => return Vec::new(),
    };
    match parse_transform_calls(&js[caller.body.0..caller.body.1], &kinds) {
        Some(ops) => ops,
        None => Vec::new(),
    }
}

/// Kotlin extractOps birebir akışı: caller → helper object → üye türleri →
/// transform çağrıları. Herhangi bir halka başarısızsa ops BOŞ döner.
pub fn extract_ops(js: &[u8]) -> Vec<CipherOp> {
    match find_decipher_caller(js) {
        Some(c) => extract_ops_from_caller(js, &c),
        None => Vec::new(),
    }
}

pub fn extract_n_ops(js: &[u8]) -> Vec<CipherOp> {
    let decipher_caller = find_decipher_caller(js);
    match find_n_caller(js, decipher_caller.as_ref()) {
        Some(c) => extract_ops_from_caller(js, &c),
        None => Vec::new(),
    }
}

// ---------------------------------------------------------------------------
// Host testleri (cargo test) — sentetik minifiye base.js örnekleriyle
// Kotlin regex sözleşmelerinin birebir doğrulaması.
// ---------------------------------------------------------------------------

#[cfg(test)]
mod tests {
    use super::*;

    /// Gerçek YT base.js düzeninin minifiye taklidi:
    /// caller `Xf=function(a){a=a.split("");Xf.pz(a,3);Xf.kS(a,40);Xf.j4(a,11);return a.join("")}`
    /// helper `var Xf={pz:function(a,b){a.splice(0,b)},kS:function(a,b){a.reverse()},j4:function(a,b){var c=a[0];a[0]=a[b%a.length];a[b%a.length]=c}};`
    const SAMPLE_JS: &[u8] = concat!(
        r#"var STS=200733;"#,
        r#"var Xf={pz:function(a,b){a.splice(0,b)},"#,
        r#"kS:function(a,b){a.reverse()},"#,
        r#"j4:function(a,b){var c=a[0];a[0]=a[b%a.length];a[b%a.length]=c}};"#,
        r#"var yg=null;Xf=function(a){a=a.split("");Xf.pz(a,3);Xf.kS(a,40);"#,
        r#"Xf.j4(a,11);Xf.pz(a,55);return a.join("")};"#,
    ).as_bytes();

    const SAMPLE_JS_WITH_N: &[u8] = concat!(
        r#"var STS=200733;"#,
        r#"var Xf={pz:function(a,b){a.splice(0,b)},"#,
        r#"kS:function(a,b){a.reverse()},"#,
        r#"j4:function(a,b){var c=a[0];a[0]=a[b%a.length];a[b%a.length]=c}};"#,
        r#"var yg=null;Xf=function(a){a=a.split("");Xf.pz(a,3);return a.join("")};"#,
        r#"var Nf={pz:function(a,b){a.splice(0,b)},"#,
        r#"kS:function(a,b){a.reverse()}};"#,
        r#"Nf=function(a){a=a.split("");Nf.kS(a);Nf.pz(a,2);return a.join("")};"#,
    ).as_bytes();

    #[test]
    fn sts_bulunur() {
        assert_eq!(parse_sts(SAMPLE_JS), Some(200733));
        assert_eq!(parse_sts(b"var x=1;"), None);
        assert_eq!(parse_sts(br#""STS": "123""#), None); // 3 hane — 5+ şart
        assert_eq!(parse_sts(br#"window.STS = "543210""#), Some(543210));
    }

    #[test]
    fn ops_dort_band_sirayla_cikarilir() {
        let script = parse_player_script(SAMPLE_JS);
        assert_eq!(script.sts, Some(200733));
        assert_eq!(
            script.ops,
            vec![
                CipherOp::Slice(3),
                CipherOp::Reverse,
                CipherOp::Swap(11),
                CipherOp::Slice(55),
            ]
        );
        assert!(script.n_ops.is_empty());
    }

    #[test]
    fn caller_yoksa_ops_bos() {
        let script = parse_player_script(b"var a=1; var b=2;");
        assert_eq!(script.ops, Vec::new());
        assert_eq!(script.n_ops, Vec::new());
    }

    #[test]
    fn bilinmeyen_transform_tumunu_iptal_eder() {
        let js = concat!(
            r#"var Xf={pz:function(a,b){a.concat(b)}};"#,
            r#"Xf=function(a){a=a.split("");Xf.pz(a,3);return a.join("")};"#,
        );
        assert_eq!(extract_ops(js.as_bytes()), Vec::new());
    }

    #[test]
    fn apply_ops_kotlin_anlamsizligiyla_uyumlu() {
        // slice(3) → "def456"; swap(2) → pos=2%6=2 → d<->f yer değişimi
        let ops = vec![CipherOp::Slice(3), CipherOp::Swap(2)];
        let out = apply_ops("abcdef456".encode_utf16().collect(), &ops);
        let s = String::from_utf16(&out).unwrap();
        assert_eq!(s, "fed456");
    }

    #[test]
    fn apply_ops_reverse_ve_bos_dizi() {
        let out = apply_ops("abc".encode_utf16().collect(), &[CipherOp::Reverse]);
        assert_eq!(String::from_utf16(&out).unwrap(), "cba");
        let empty = apply_ops(Vec::new(), &[CipherOp::Swap(3), CipherOp::Reverse]);
        assert!(empty.is_empty());
    }

    #[test]
    fn apply_ops_handles_extreme_indices_without_wrapping() {
        let out = apply_ops(
            "abc".encode_utf16().collect(),
            &[
                CipherOp::Swap(i32::MIN),
                CipherOp::Slice(i32::MAX),
            ],
        );
        assert!(out.is_empty());
    }

    #[test]
    fn overflowing_transform_arguments_cancel_parsing_safely() {
        let js = concat!(
            r#"var Xf={pz:function(a,b){a.splice(0,b)}};"#,
            r#"Xf=function(a){a=a.split("");Xf.pz(a,999999999999999999999);"#,
            r#"return a.join("")};"#,
        );
        assert!(extract_ops(js.as_bytes()).is_empty());
    }

    #[test]
    fn sts_overflow_does_not_hide_later_valid_value() {
        assert_eq!(
            parse_sts(br#"var x="STS:999999999999999999999";var y="STS:12345";"#),
            Some(12345)
        );
    }

    #[test]
    fn single_argument_reverse_transform_desteklenir() {
        // YouTube base.js single-arg reverse transform: Xf.kS(a) without second comma/arg
        let js = concat!(
            r#"var Xf={kS:function(a){a.reverse()}};"#,
            r#"Xf=function(a){a=a.split("");Xf.kS(a);return a.join("")};"#,
        );
        let ops = extract_ops(js.as_bytes());
        assert_eq!(ops, vec![CipherOp::Reverse]);
    }

    #[test]
    fn long_32_char_identifier_desteklenir() {
        // Identifiers up to 32 characters with underscores and dollars (each exactly 32 chars)
        let js = concat!(
            r#"var _helper_obj_long_name_32_chars_$={kS_method_with_long_name_32_char:function(a){a.reverse()}};"#,
            r#"_helper_obj_long_name_32_chars_$=function(a){a=a.split("");_helper_obj_long_name_32_chars_$.kS_method_with_long_name_32_char(a);return a.join("")};"#,
        );
        let ops = extract_ops(js.as_bytes());
        assert_eq!(ops, vec![CipherOp::Reverse]);
    }

    #[test]
    fn deobfuscate_n_preserves_token() {
        // Bu test hiç script parse etmez → (test build'inde thread-local)
        // cache'i daima boştur; fallback yoluna düşer ve tokenı aynen korur.
        // M1-NATIVE-TESTISO öncesinde küresel LATEST_SCRIPT yüzünden paralel
        // koşan bir testin SAMPLE_JS_WITH_N parse'ı buraya sızıp "kot321cba"
        // üretebiliyordu.
        let result = deobfuscate_n(0, "abc123token").unwrap();
        assert_eq!(result, "abc123token");
    }

    #[test]
    fn baska_threadin_parsei_bu_threadin_fallbackini_bozmaz() {
        // Regresyon (M1-NATIVE-TESTISO): küresel cache döneminde (1) bu
        // thread'de n_ops'lu script parse edildikten hemen sonra (2) YENİ bir
        // thread'de deobfuscate_n(0, ...) çağrısı, o thread küresel cache'i
        // görüp "abc123token"ı Reverse+Slice(2) ile "kot321cba"ya çevirirdi.
        // Thread-local izolasyonla yeni thread'in cache'i boş kalır → token
        // korunur. Üretim (cfg(not(test))) cache'i küresel tuttuğundan JNI'nin
        // parse → deobfuscate(0) sözleşmesi değişmez.
        let script = parse_player_script(SAMPLE_JS_WITH_N);
        assert_eq!(script.n_ops, vec![CipherOp::Reverse, CipherOp::Slice(2)]);

        let handle = std::thread::spawn(|| deobfuscate_n(0, "abc123token").unwrap());
        assert_eq!(handle.join().unwrap(), "abc123token");
    }

    #[test]
    fn n_ops_extracted_and_deobfuscated_properly() {
        let script = parse_player_script(SAMPLE_JS_WITH_N);
        assert_eq!(script.ops, vec![CipherOp::Slice(3)]);
        assert_eq!(script.n_ops, vec![CipherOp::Reverse, CipherOp::Slice(2)]);

        // Test with latest registered script (ptr = 0)
        let result = deobfuscate_n(0, "abcdef").unwrap();
        // "abcdef" reverse -> "fedcba" -> slice(2) -> "dcba"
        assert_eq!(result, "dcba");
    }

    #[test]
    fn n_ops_extracted_via_get_n_pattern() {
        let js = concat!(
            r#"var STS=200733;"#,
            r#"var Xf={pz:function(a,b){a.splice(0,b)}};"#,
            r#"Xf=function(a){a=a.split("");Xf.pz(a,3);return a.join("")};"#,
            r#"var Df={pz:function(a,b){a.splice(0,b)}};"#,
            r#"Df=function(a){a=a.split("");Df.pz(a,1);return a.join("")};"#,
            r#"var $Nf_1={kS:function(a){a.reverse()}};"#,
            r#"$Nf_1=function(a){a=a.split("");$Nf_1.kS(a);return a.join("")};"#,
            r#"var z=a.get("n");if(z){a.set("n",$Nf_1(z));}"#,
        ).as_bytes();

        assert_eq!(find_n_func_name_near_get(js), Some(b"$Nf_1".to_vec()));

        let script = parse_player_script(js);
        assert_eq!(script.ops, vec![CipherOp::Slice(3)]);
        assert_eq!(script.n_ops, vec![CipherOp::Reverse]);

        let result = deobfuscate_n(0, "hello").unwrap();
        assert_eq!(result, "olleh");
    }

    #[test]
    fn n_ops_extracted_via_short_circuit_and_pattern() {
        let js = concat!(
            r#"var Xf={pz:function(a,b){a.splice(0,b)}};"#,
            r#"Xf=function(a){a=a.split("");Xf.pz(a,3);return a.join("")};"#,
            r#"var $_n={kS:function(a){a.reverse()}};"#,
            r#"$_n=function(a){a=a.split("");$_n.kS(a);return a.join("")};"#,
            r#"b=a.get("n")&&(b=$_n(b));"#,
        ).as_bytes();

        assert_eq!(find_n_func_name_near_get(js), Some(b"$_n".to_vec()));
        let script = parse_player_script(js);
        assert_eq!(script.n_ops, vec![CipherOp::Reverse]);
    }

    #[test]
    fn deobfuscate_n_with_registered_ptr() {
        let script = parse_player_script(SAMPLE_JS_WITH_N);
        let ptr = registry::register_script(script);
        assert!(ptr > 0);

        let result = deobfuscate_n(ptr, "abcdef").unwrap();
        assert_eq!(result, "dcba");
        registry::unregister_script(ptr);
    }

    #[test]
    fn deobfuscate_n_empty_input() {
        assert_eq!(deobfuscate_n(0, "").unwrap(), "");
    }
}
