# -*- coding: utf-8 -*-
"""YSIKEN-OPS cache denetim aracı (wilcom_ai projesindeki denetleyiciden port).

Görevler:
1. OpenCode oturumlarını dışa aktarır: önce `opencode session export` CLI'sı,
   olmazsa HTTP `/api/experimental/session/{id}/export` (sunucu URL/şifresi
   `~\\.local\\state\\opencode\\service.json` dosyasından okunur).
2. Tur bazlı token analizi: her tur için input / cache_read / cache_write /
   output; genel ve turn-2+ cache hit oranı.
3. SOĞUK PREFIX KIRILMASI detektörü (F-03 formülü): 64-token KV blok
   granülerliği, 128 tolerans. Beklenen cache_read'in altında kalınca
   `cold_prefix_break` kaydı (hangi tur, kaç token eksik).
4. STATİK PREFIX LINT: statik sistem promptu dosyalarında dinamik içerik
   (tarih / 40-hex git SHA / görev-job ID / sayaç) taraması + her dosyanın
   SHA-256 parmak izi. Görev mesajlarında ID serbesttir; lint yalnızca
   statik prefix dosyalarını tarar.
5. Baseline: `.agents/runtime.json` içindeki `cache` bölümü — ilk koşuda
   kaydeder, sonraki koşularda regresyona karşı uyarır.
6. Rapor: konsola insan-okur özet + `.agents/ops/cache_reports/` altına
   JSON+MD rapor (rapor dosyalarında tarih SERBESTTİR; veri dosyasıdır).

Çıkış kodları:
  0  kapı PASS (soğuk kırılma <= izin verilen VE statik lint bulgusu yok)
  1  kapı FAIL (gate olarak kullanılabilir)
  2  işletim hatası (oturum dışa aktarılamadı / sunucu yok vb.)
"""
from __future__ import annotations

import argparse
import base64
import datetime as dt
import hashlib
import json
import os
import pathlib
import re
import shutil
import subprocess
import sys
import tempfile
import urllib.request
from typing import Any, Dict, List, Optional, Tuple

EXIT_OK = 0
EXIT_FAIL = 1
EXIT_INVALID = 2

# Bu dosyanın bulunduğu scripts/ dizininin üstü = proje kökü.
PROJECT_ROOT = pathlib.Path(__file__).resolve().parent.parent

# OpenCode serve durum dosyası (watchdog deseni: ~ = %USERPROFILE%).
SERVICE_JSON_REL = r"~\.local\state\opencode\service.json"

DEFAULT_RUNTIME_JSON = PROJECT_ROOT / ".agents" / "runtime.json"
DEFAULT_REPORTS_DIR = PROJECT_ROOT / ".agents" / "ops" / "cache_reports"

# Statik prefix dosyaları: sistem promptuna giren, oturum boyunca SABİT
# kalması gerekenler. Görev/job ID desenleri görev MESAJLARINDA serbesttir;
# yalnızca bu dosyalarda yasaktır.
STATIC_PREFIX_GLOBS = [
    "AGENTS.md",
    ".opencode/AGENTS_CORE.md",
    ".opencode/agents/*.md",
    ".opencode/commands/*.md",
]

# F-03 parametreleri: 64-token KV blok granülerliği, 128 tolerans.
KV_BLOCK = 64
KV_TOLERANCE = 128
TOLERANCE_MIN_CONTEXT = 256

_SESSION_ID_RX = re.compile(r"^[A-Za-z0-9_\-]+$")

# Dinamik içerik desenleri (statik prefix dosyalarında yasak).
DYNAMIC_PATTERNS: List[Tuple[str, "re.Pattern[str]"]] = [
    (
        "tarih",
        re.compile(
            r"\b20\d{2}[-/]\d{1,2}[-/]\d{1,2}(?:[T ]\d{1,2}:\d{2}(?::\d{2})?Z?)?\b"
        ),
    ),
    ("git_sha_40hex", re.compile(r"\b[0-9a-f]{40}\b")),
    ("is_id", re.compile(r"\b[A-Z]+-\d{8}-\d+\b")),
    ("task_id", re.compile(r"\bTASK-\d+\b")),
    ("gorev_ref", re.compile(r"\bM\d-J\d+\b")),
    ("sayac", re.compile(r"\bactive_tasks\s*[:=]\s*\d+\b", re.IGNORECASE)),
]


class CacheAuditError(Exception):
    """Anlaşılır hata + kanonik çıkış kodu taşıyan istisna."""

    def __init__(self, message: str, exit_code: int = EXIT_INVALID) -> None:
        super().__init__(message)
        self.exit_code = exit_code


# Windows konsollarında Türkçe karakterlerin çökmesini önle.
try:
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")
except Exception:
    pass


def _tk(obj: Dict[str, Any], *path: str) -> int:
    """Güvenli int erişimi: eksik/bozuk yollarda 0 döner."""
    cur: Any = obj
    for k in path:
        if not isinstance(cur, dict) or k not in cur:
            return 0
        cur = cur[k]
    try:
        return int(cur or 0)
    except Exception:
        return 0


def _log(msg: str) -> None:
    print(msg, flush=True)


# ---------------------------------------------------------------------------
# 1) Oturum dışa aktarımı: CLI → HTTP → anlaşılır hata
# ---------------------------------------------------------------------------


def resolve_opencode_bin() -> Optional[str]:
    """Windows'ta .CMD sarmalayıcısını atlayarak gerçek exe'yi bulur."""
    exe = shutil.which("opencode.exe")
    if exe:
        return exe
    cand = shutil.which("opencode")
    if cand:
        p = pathlib.Path(cand)
        if p.suffix.lower() in {".cmd", ".bat"}:
            npm_exe = p.parent / "node_modules" / "@opencode" / "cli" / "bin" / "opencode.exe"
            if npm_exe.is_file():
                return str(npm_exe)
        return cand
    fallback = pathlib.Path(
        os.path.expandvars(r"%APPDATA%\npm\node_modules\@opencode\cli\bin\opencode.exe")
    )
    if fallback.is_file():
        return str(fallback)
    return None


def read_service_info(verbose: bool = False) -> Optional[Dict[str, Any]]:
    """`service.json`'dan sunucu URL/şifresini okur (watchdog deseni)."""
    path = pathlib.Path(os.path.expanduser(SERVICE_JSON_REL))
    if not path.is_file():
        if verbose:
            _log(f"[bilgi] Sunucu durum dosyası yok: {path}")
        return None
    try:
        obj = json.loads(path.read_text(encoding="utf-8-sig"))
    except Exception as exc:
        if verbose:
            _log(f"[uyarı] service.json okunamadı: {exc}")
        return None
    if not isinstance(obj, dict) or not obj.get("url") or not obj.get("password"):
        if verbose:
            _log("[uyarı] service.json içinde url/password eksik.")
        return None
    return obj


def _api_get_json(svc: Dict[str, Any], api_path: str, timeout: float = 15.0) -> Any:
    """Basic auth ile OpenCode sunucusundan JSON çeker; hatalarda exception."""
    url = str(svc["url"]).rstrip("/") + api_path
    tok = base64.b64encode(f"opencode:{svc['password']}".encode("utf-8")).decode("ascii")
    headers = {"Accept": "application/json", "Authorization": f"Basic {tok}"}
    req = urllib.request.Request(url, headers=headers, method="GET")
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        raw = resp.read().decode("utf-8", errors="replace")
    return json.loads(raw) if raw.strip() else None


def _export_via_cli(sid: str) -> Optional[Dict[str, Any]]:
    """`opencode session export <id>` CLI'sını dener (önce doğrudan exe,
    olmazsa PowerShell boru hattı ile geçici dosyaya)."""
    exe = resolve_opencode_bin()
    if not exe:
        return None
    # 1a) Doğrudan exe: stdout saf JSON ise en hızlı yol.
    if pathlib.Path(exe).suffix.lower() == ".exe":
        try:
            proc = subprocess.run(
                [exe, "session", "export", sid],
                capture_output=True,
                text=True,
                encoding="utf-8",
                errors="replace",
                timeout=90,
            )
            if proc.returncode == 0 and proc.stdout.strip():
                obj = json.loads(proc.stdout)
                if isinstance(obj, dict):
                    return obj
        except Exception:
            pass
    # 1b) .cmd sarmalayıcı / exe yok: PowerShell Out-File deseni.
    tmp = pathlib.Path(tempfile.gettempdir()) / f"ysiken_cache_export_{sid}.json"
    try:
        if tmp.exists():
            tmp.unlink()
        cmd = f"opencode session export {sid} | Out-File -LiteralPath '{tmp}' -Encoding utf8"
        subprocess.run(
            ["powershell", "-NoProfile", "-Command", cmd],
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=90,
        )
        if tmp.exists():
            obj = json.loads(tmp.read_text(encoding="utf-8-sig", errors="replace"))
            if isinstance(obj, dict):
                return obj
    except Exception:
        pass
    finally:
        try:
            if tmp.exists():
                tmp.unlink()
        except OSError:
            pass
    return None


def _export_via_api(sid: str) -> Optional[Dict[str, Any]]:
    """HTTP `/api/experimental/session/{id}/export` (service.json kimliğiyle)."""
    svc = read_service_info()
    if not svc:
        return None
    try:
        obj = _api_get_json(svc, f"/api/experimental/session/{sid}/export", timeout=15.0)
    except Exception:
        return None
    if isinstance(obj, dict) and isinstance(obj.get("data"), dict):
        return obj["data"]
    if isinstance(obj, dict):
        return obj
    return None


def export_session(sid: str, verbose: bool = False) -> Tuple[Dict[str, Any], str]:
    """Tek oturumu dışa aktarır; iki yol da başarısızsa anlaşılır hata verir."""
    if not _SESSION_ID_RX.match(sid):
        raise CacheAuditError(
            f"Geçersiz oturum kimliği: '{sid}' (yalnız harf/rakam/_/- kabul edilir).",
            EXIT_INVALID,
        )
    data = _export_via_cli(sid)
    if data is not None:
        if verbose:
            _log(f"[bilgi] {sid}: CLI dışa aktarımı başarılı.")
        return data, "cli"
    if verbose:
        _log(f"[bilgi] {sid}: CLI dışa aktarımı başarısız, HTTP deneniyor...")
    data = _export_via_api(sid)
    if data is not None:
        if verbose:
            _log(f"[bilgi] {sid}: HTTP dışa aktarımı başarılı.")
        return data, "api"
    raise CacheAuditError(
        f"Oturum dışa aktarılamadı ({sid}). `opencode session export` CLI'sı ve "
        f"HTTP /api/experimental/session/{sid}/export denemesi de başarısız. "
        "OpenCode sunucusu çalışıyor mu? service.json: "
        f"{os.path.expanduser(SERVICE_JSON_REL)}",
        EXIT_INVALID,
    )


def list_active_sessions(verbose: bool = False) -> List[str]:
    """/api/session/active üzerinden aktif oturum kimliklerini listeler."""
    svc = read_service_info(verbose=verbose)
    if not svc:
        raise CacheAuditError(
            "'Tüm aktifler' modu OpenCode sunucusu gerektirir ancak service.json "
            f"okunamadı: {os.path.expanduser(SERVICE_JSON_REL)}. Sunucuyu başlatın "
            "veya tek oturum için --session <id> kullanın (CLI dışa aktarımı).",
            EXIT_INVALID,
        )
    try:
        obj = _api_get_json(svc, "/api/session/active", timeout=10.0)
    except Exception as exc:
        raise CacheAuditError(
            f"Aktif oturumlar listelenemedi ({svc['url']}/api/session/active): {exc}. "
            "Sunucu kapalı olabilir; tek oturum için --session <id> deneyin.",
            EXIT_INVALID,
        ) from exc
    data = obj.get("data") if isinstance(obj, dict) else obj
    sids: List[str] = []
    if isinstance(data, dict):
        sids = [str(k) for k in data.keys()]
    elif isinstance(data, list):
        for item in data:
            if isinstance(item, dict) and item.get("id"):
                sids.append(str(item["id"]))
    return sorted(sids)


# ---------------------------------------------------------------------------
# 2-3) Tur bazlı analiz + F-03 soğuk prefix kırılması
# ---------------------------------------------------------------------------


def analyze_export_data(
    data: Dict[str, Any],
    session_id: str = "unknown",
    runtime_cfg: Optional[Dict[str, Any]] = None,
    export_method: str = "n/a",
) -> Dict[str, Any]:
    """Dışa aktarılan oturum verisini tur bazlı cache metriğine çevirir."""
    msgs: Any = data.get("messages") or data.get("data") or []
    if isinstance(msgs, dict):
        msgs = msgs.get("messages", [])
    if not isinstance(msgs, list):
        msgs = []

    assistants: List[Dict[str, Any]] = []
    for m in msgs:
        if not isinstance(m, dict):
            continue
        info = m.get("info") if isinstance(m.get("info"), dict) else {}
        role = m.get("type") or m.get("role") or info.get("role")
        if role == "assistant":
            assistants.append(m)

    turns: List[Dict[str, Any]] = []
    cold_breaks: List[Dict[str, Any]] = []
    model_used: Optional[str] = None

    for idx, m in enumerate(assistants):
        info = m.get("info") if isinstance(m.get("info"), dict) else {}
        tok_root = m if "tokens" in m else info
        inp = _tk(tok_root, "tokens", "input")
        cr = _tk(tok_root, "tokens", "cache", "read")
        cw = _tk(tok_root, "tokens", "cache", "write")
        out = _tk(tok_root, "tokens", "output")
        ctx_t = inp + cr

        mobj = m.get("model") or info.get("model") or {}
        if isinstance(mobj, dict) and mobj.get("providerID") and mobj.get("id"):
            model_used = f"{mobj['providerID']}/{mobj['id']}"
        elif isinstance(mobj, str):
            model_used = mobj

        if idx >= 1:
            c_prev = turns[idx - 1]["context_tokens"]
            if c_prev >= KV_BLOCK:
                # F-03: 64-token blok granülerliği; büyük bağlamlarda 128
                # tolerans düşülür (blok sınırı yuvarlaması).
                raw_expected = (c_prev // KV_BLOCK) * KV_BLOCK
                if c_prev >= TOLERANCE_MIN_CONTEXT:
                    expected_cached = max(0, raw_expected - KV_TOLERANCE)
                else:
                    expected_cached = raw_expected
                if cr < expected_cached:
                    cold_breaks.append(
                        {
                            "turn": idx + 1,
                            "prev_context": c_prev,
                            "expected_cached": expected_cached,
                            "actual_cache_read": cr,
                            "missing_tokens": expected_cached - cr,
                        }
                    )

        turns.append(
            {
                "turn": idx + 1,
                "input": inp,
                "cache_read": cr,
                "cache_write": cw,
                "output": out,
                "context_tokens": ctx_t,
            }
        )

    sum_in = sum(t["input"] for t in turns)
    sum_cr = sum(t["cache_read"] for t in turns)
    sum_cw = sum(t["cache_write"] for t in turns)
    sum_out = sum(t["output"] for t in turns)
    denom_all = sum_in + sum_cr
    hit_ratio = (sum_cr / denom_all) if denom_all > 0 else 0.0

    t2_in = sum(t["input"] for t in turns[1:])
    t2_cr = sum(t["cache_read"] for t in turns[1:])
    t2_denom = t2_in + t2_cr
    turn2plus_hit_ratio = (t2_cr / t2_denom) if t2_denom > 0 else 0.0

    used_tokens = turns[-1]["context_tokens"] if turns else 0
    ctx_limit = None
    if runtime_cfg and model_used:
        limits_map = runtime_cfg.get("context_limit_tokens", {})
        if isinstance(limits_map, dict):
            raw_lim = limits_map.get(model_used)
            if isinstance(raw_lim, (int, float)) and raw_lim > 0:
                ctx_limit = int(raw_lim)

    return {
        "session_id": session_id,
        "model": model_used,
        "export_method": export_method,
        "turns": len(turns),
        "sum_input": sum_in,
        "sum_cache_read": sum_cr,
        "sum_cache_write": sum_cw,
        "sum_output": sum_out,
        "used_tokens": used_tokens,
        "context_limit_tokens": ctx_limit if ctx_limit is not None else "OLCULEMEDI",
        "hit_ratio": hit_ratio,
        "turn2plus_hit_ratio": turn2plus_hit_ratio,
        "turn2plus_cache_read": t2_cr,
        "turn2plus_denom": t2_denom,
        "cold_prefix_breaks": len(cold_breaks),
        "cold_break_details": cold_breaks,
        "turn_table": turns,
    }


# ---------------------------------------------------------------------------
# 4) Statik prefix lint + SHA-256 parmak izleri
# ---------------------------------------------------------------------------


def check_static_prefix_files(
    root: pathlib.Path, globs: List[str], verbose: bool = False
) -> Dict[str, Any]:
    """Statik prefix dosyalarında dinamik içerik arar; eksik dosyalar
    paralel inşa aşamasında olabileceğinden uyarı verir, ÇÖKMEZ.

    `globs` ya runtime.json SSOT listesinden ya da varsayılan listeden gelir."""
    files_report: List[Dict[str, Any]] = []
    findings: List[Dict[str, Any]] = []
    warnings: List[Dict[str, Any]] = []
    h = hashlib.sha256()
    total_bytes = 0
    seen: set = set()

    for pattern in globs:
        try:
            matches = sorted(root.glob(pattern))
        except Exception as exc:
            warnings.append({"glob": pattern, "reason": f"glob hatası: {exc}"})
            continue
        if not matches:
            warnings.append(
                {
                    "glob": pattern,
                    "reason": "dosya/dizin yok (paralel inşa sürüyor olabilir)",
                }
            )
            continue
        for f in matches:
            if not f.is_file() or f in seen:
                continue
            seen.add(f)
            try:
                raw_bytes = f.read_bytes()
            except OSError as exc:
                warnings.append({"glob": pattern, "reason": f"okunamadı: {f} ({exc})"})
                continue
            sha = hashlib.sha256(raw_bytes).hexdigest()
            total_bytes += len(raw_bytes)
            h.update(raw_bytes)
            text = raw_bytes.decode("utf-8", errors="replace")
            file_findings = 0
            for lineno, line in enumerate(text.splitlines(), start=1):
                for pname, rx in DYNAMIC_PATTERNS:
                    m = rx.search(line)
                    if m:
                        findings.append(
                            {
                                "file": str(f),
                                "line": lineno,
                                "pattern": pname,
                                "match": m.group(0),
                            }
                        )
                        file_findings += 1
            files_report.append(
                {"file": str(f), "sha256": sha, "bytes": len(raw_bytes), "findings": file_findings}
            )
            if verbose:
                status = "TEMİZ" if file_findings == 0 else f"{file_findings} bulgu"
                _log(f"[lint] {f.name}: {status} (sha256 {sha[:12]}…)")
    return {
        "root": str(root),
        "globs": globs,
        "files": files_report,
        "warnings": warnings,
        "findings": findings,
        "clean": len(findings) == 0,
        "total_bytes": total_bytes,
        "combined_sha256": h.hexdigest() if files_report else None,
    }


# ---------------------------------------------------------------------------
# 5) Baseline: .agents/runtime.json `cache` bölümü
# ---------------------------------------------------------------------------


def load_runtime_raw(
    runtime_json: pathlib.Path, verbose: bool = False
) -> Tuple[Dict[str, Any], Optional[str]]:
    """runtime.json'u dayanıklı biçimde okur: yoksa/bozuksa boş sözlük."""
    if not runtime_json.is_file():
        return {}, None
    try:
        obj = json.loads(runtime_json.read_text(encoding="utf-8-sig"))
    except Exception as exc:
        if verbose:
            _log(f"[uyarı] runtime.json okunamadı ({exc}); boş varsayılıyor.")
        return {}, f"runtime.json okunamadı: {exc}"
    if not isinstance(obj, dict):
        return {}, "runtime.json kökü dict değil; cache bölümü yok sayıldı."
    return obj, None


def extract_cache_section(raw: Dict[str, Any]) -> Dict[str, Any]:
    cache = raw.get("cache")
    if not isinstance(cache, dict):
        return {}
    return cache


def atomic_write_json(path: pathlib.Path, obj: Any) -> None:
    """Kilitlenmeye dayanıklı atomik JSON yazımı (Windows os.replace)."""
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.parent / f".{path.name}.tmp.{os.getpid()}"
    data = json.dumps(obj, ensure_ascii=False, indent=2) + "\n"
    with open(tmp, "w", encoding="utf-8", newline="\n") as fh:
        fh.write(data)
        fh.flush()
        os.fsync(fh.fileno())
    for attempt in range(10):
        try:
            os.replace(tmp, path)
            return
        except PermissionError:
            if attempt == 9:
                try:
                    tmp.unlink()
                except OSError:
                    pass
                raise
            import time

            time.sleep(0.01 * (attempt + 1))


def update_baseline(
    raw: Dict[str, Any],
    cache: Dict[str, Any],
    current: Optional[Dict[str, Any]],
    no_write: bool,
    runtime_json: pathlib.Path,
) -> Tuple[Dict[str, Any], List[str]]:
    """Baseline'ı ilk koşuda kaydeder; sonraki koşularda regresyona karşı uyarır.
    `no_write` doğrusysa yalnız karşılaştırma yapılır, dosya yazılmaz."""
    notes: List[str] = []
    cache = dict(cache)
    cache.setdefault("cold_prefix_breaks_allowed", 0)
    baseline_t2 = cache.get("baseline_turn2plus_hit_ratio")
    baseline_all = cache.get("baseline_overall_hit_ratio")

    has_current = bool(current) and current.get("turn2plus_denom", 0) > 0

    if (baseline_t2 is None or baseline_all is None) and has_current:
        cache["baseline_turn2plus_hit_ratio"] = current["turn2plus_hit_ratio"]
        cache["baseline_overall_hit_ratio"] = current["overall_hit_ratio"]
        cache["baseline_recorded_at"] = dt.datetime.now().astimezone().isoformat(timespec="seconds")
        notes.append(
            "Baseline İLK ÖLÇÜM: turn2+=%.4f, genel=%.4f%s"
            % (
                current["turn2plus_hit_ratio"],
                current["overall_hit_ratio"],
                " (mevcut koşu için)" if no_write else "",
            )
        )
    elif has_current:
        for label, base_val, cur_val in (
            ("turn2plus", baseline_t2, current["turn2plus_hit_ratio"]),
            ("overall", baseline_all, current["overall_hit_ratio"]),
        ):
            if isinstance(base_val, (int, float)) and cur_val < float(base_val) - 1e-9:
                notes.append(
                    "REGRESYON UYARISI: %s hit oranı %.4f < baseline %.4f"
                    % (label, cur_val, float(base_val))
                )
        if not notes:
            notes.append("Baseline karşılaştırması: regresyon yok.")

    if no_write:
        notes.append("--no-baseline-write: runtime.json'a yazılmadı.")
    else:
        raw = dict(raw)
        raw["cache"] = cache
        try:
            atomic_write_json(runtime_json, raw)
            notes.append(f"runtime.json güncellendi: {runtime_json}")
        except Exception as exc:
            notes.append(f"UYARI: runtime.json yazılamadı ({exc}); baseline bellekte kaldı.")
    return cache, notes


# ---------------------------------------------------------------------------
# 6) Raporlama
# ---------------------------------------------------------------------------


def _pct(x: float) -> str:
    return f"{x * 100:.2f}%"


def print_summary(payload: Dict[str, Any], verbose: bool) -> None:
    agg = payload["aggregate"]
    _log("")
    _log("=== YSIKEN-OPS CACHE DENETİMİ ===")
    _log(f"Tarih           : {payload['generated_at']}")
    _log(f"Oturum sayısı   : {agg['session_count']}")
    _log(f"Toplam input    : {agg['sum_input']:,} token")
    _log(f"Toplam cache rd : {agg['sum_cache_read']:,} token")
    _log(f"Toplam cache wr : {agg['sum_cache_write']:,} token")
    _log(f"Toplam output   : {agg['sum_output']:,} token")
    _log(f"Genel hit oranı : {_pct(agg['hit_ratio'])}")
    _log(f"Turn-2+ hit ora: {_pct(agg['turn2plus_hit_ratio'])}")
    for s in payload["sessions"]:
        _log(
            f"  [{s['session_id']}] model={s['model'] or '?'} tur={s['turns']} "
            f"genel={_pct(s['hit_ratio'])} turn2+={_pct(s['turn2plus_hit_ratio'])} "
            f"soğuk_kırılma={s['cold_prefix_breaks']} (yöntem: {s['export_method']})"
        )
        if verbose:
            _log("  Tur |   input | cache_rd | cache_wr |  output | context")
            for t in s["turn_table"]:
                _log(
                    "  %3d | %7d | %8d | %8d | %7d | %7d"
                    % (t["turn"], t["input"], t["cache_read"], t["cache_write"], t["output"], t["context_tokens"])
                )
        for b in s["cold_break_details"]:
            _log(
                f"  !! SOĞUK PREFIX KIRILMASI tur {b['turn']}: beklenen {b['expected_cached']:,}, "
                f"gerçek {b['actual_cache_read']:,} (eksik {b['missing_tokens']:,} token)"
            )
    _log(f"Soğuk kırılma   : {agg['cold_prefix_breaks']} / izin verilen {payload['gate']['cold_prefix_breaks_allowed']}")
    lint = payload["prefix_lint"]
    _log(f"Statik lint     : {len(lint['findings'])} bulgu, {len(lint['files'])} dosya tarandı, "
         f"{len(lint['warnings'])} uyarı (eksik dosya) · liste: {lint.get('source', 'varsayılan')}")
    for fnd in lint["findings"][:20]:
        _log(f"  !! {fnd['file']}:{fnd['line']} [{fnd['pattern']}] → {fnd['match']}")
    for w in lint["warnings"][:20]:
        _log(f"  ?? {w['glob']}: {w['reason']}")
    for note in payload["baseline_notes"]:
        _log(f"  » {note}")
    _log(f"KAPI SONUCU     : {payload['gate']['result']} (exit {payload['gate']['exit_code']})")
    _log(f"Raporlar        : {payload['report_json']}")
    _log(f"                  {payload['report_md']}")


def build_md_report(payload: Dict[str, Any]) -> str:
    agg = payload["aggregate"]
    gate = payload["gate"]
    lines: List[str] = []
    lines.append("# YSIKEN-OPS Cache Denetim Raporu")
    lines.append("")
    lines.append(f"- Üretim zamanı: {payload['generated_at']}")
    lines.append(f"- Oturum sayısı: {agg['session_count']}")
    lines.append(f"- Genel hit oranı: {_pct(agg['hit_ratio'])} · Turn-2+: {_pct(agg['turn2plus_hit_ratio'])}")
    lines.append(f"- Toplam token — input: {agg['sum_input']:,}, cache_read: {agg['sum_cache_read']:,}, "
                 f"cache_write: {agg['sum_cache_write']:,}, output: {agg['sum_output']:,}")
    lines.append(f"- Soğuk prefix kırılması: {agg['cold_prefix_breaks']} (izin: {gate['cold_prefix_breaks_allowed']})")
    lines.append(f"- Statik prefix lint bulgusu: {len(payload['prefix_lint']['findings'])}")
    lines.append(f"- KAPI: **{gate['result']}** (exit {gate['exit_code']})")
    lines.append("")
    lines.append("## Oturumlar")
    lines.append("")
    lines.append("| Oturum | Model | Tur | Genel hit | Turn-2+ hit | Soğuk kırılma | Yöntem |")
    lines.append("|---|---|---|---|---|---|---|")
    for s in payload["sessions"]:
        lines.append(
            f"| {s['session_id']} | {s['model'] or '?'} | {s['turns']} | {_pct(s['hit_ratio'])} "
            f"| {_pct(s['turn2plus_hit_ratio'])} | {s['cold_prefix_breaks']} | {s['export_method']} |"
        )
    lines.append("")
    breaks = [b for s in payload["sessions"] for b in s["cold_break_details"]]
    if breaks:
        lines.append("## Soğuk Prefix Kırılma Detayları (F-03)")
        lines.append("")
        lines.append("| Tur | Önceki bağlam | Beklenen cache | Gerçek cache | Eksik token |")
        lines.append("|---|---|---|---|---|")
        for b in breaks:
            lines.append(
                f"| {b['turn']} | {b['prev_context']:,} | {b['expected_cached']:,} "
                f"| {b['actual_cache_read']:,} | {b['missing_tokens']:,} |"
            )
        lines.append("")
    lint = payload["prefix_lint"]
    lines.append("## Statik Prefix Lint")
    lines.append("")
    if lint["files"]:
        lines.append("| Dosya | SHA-256 | Boyut | Bulgu |")
        lines.append("|---|---|---|---|")
        for f in lint["files"]:
            lines.append(f"| `{f['file']}` | `{f['sha256']}` | {f['bytes']:,} | {f['findings']} |")
    else:
        lines.append("_Taranabilir statik prefix dosyası yok (paralel inşa)._")
    lines.append("")
    if lint["findings"]:
        lines.append("**Bulgular (statik dosyada dinamik içerik):**")
        lines.append("")
        for fnd in lint["findings"]:
            lines.append(f"- `{fnd['file']}:{fnd['line']}` [{fnd['pattern']}] → `{fnd['match']}`")
        lines.append("")
    if lint["warnings"]:
        lines.append("**Uyarılar (eksik dosya/dizin — paralel inşa normaldir):**")
        lines.append("")
        for w in lint["warnings"]:
            lines.append(f"- `{w['glob']}`: {w['reason']}")
        lines.append("")
    if payload["baseline"]:
        b = payload["baseline"]
        lines.append("## Baseline")
        lines.append("")
        lines.append(f"- turn2+: {b.get('baseline_turn2plus_hit_ratio')} · genel: {b.get('baseline_overall_hit_ratio')}")
        lines.append(f"- Kayıt: {b.get('baseline_recorded_at', 'yok')}")
        lines.append("")
    if payload["baseline_notes"]:
        lines.append("## Baseline Notları")
        lines.append("")
        for note in payload["baseline_notes"]:
            lines.append(f"- {note}")
        lines.append("")
    return "\n".join(lines)


# ---------------------------------------------------------------------------
# main
# ---------------------------------------------------------------------------


def main(argv: Optional[List[str]] = None) -> int:
    parser = argparse.ArgumentParser(
        prog="cache_audit.py",
        description=(
            "YSIKEN-OPS cache denetim aracı: OpenCode oturumlarının KV-cache "
            "hit oranlarını ölçer, F-03 soğuk prefix kırılmalarını tespit eder, "
            "statik prefix dosyalarını lint'ler ve baseline'a karşı karşılaştırır."
        ),
        epilog=(
            "Örnekler:\n"
            "  python scripts/cache_audit.py --session ses_XXXX --verbose\n"
            "  python scripts/cache_audit.py                (tüm aktif oturumlar)\n"
            "  python scripts/cache_audit.py --no-baseline-write --json\n"
            "\nÇıkış kodları: 0=PASS, 1=KAPI FAIL (soğuk kırılma/lint bulgusu), "
            "2=işletim hatası."
        ),
        formatter_class=argparse.RawDescriptionHelpFormatter,
    )
    parser.add_argument(
        "--session",
        default=None,
        help="Tek oturum kimliği (ör. ses_XXXX). Verilmezse tüm AKTİF oturumlar denetlenir.",
    )
    parser.add_argument(
        "--no-baseline-write",
        action="store_true",
        help="runtime.json'a baseline yazma; yalnız karşılaştır.",
    )
    parser.add_argument("--verbose", action="store_true", help="Ayrıntılı tur tablosu ve tanılama.")
    parser.add_argument(
        "--export-file",
        nargs="+",
        default=[],
        metavar="JSON",
        help="Oturum dışa aktarım dosyalarından çevrimdışı analiz (sunucu gerekmez).",
    )
    parser.add_argument(
        "--runtime-json",
        default=None,
        help="runtime.json yolu (varsayılan: <kök>/.agents/runtime.json).",
    )
    parser.add_argument(
        "--reports-dir",
        default=None,
        help="Rapor dizini (varsayılan: <kök>/.agents/ops/cache_reports).",
    )
    parser.add_argument(
        "--root",
        default=None,
        help="Proje kökü (varsayılan: script'in üst dizini). Test için kumakutusu verilebilir.",
    )
    parser.add_argument("--json", action="store_true", help="Tam sonucu stdout'a JSON olarak bas.")
    args = parser.parse_args(argv)

    root = pathlib.Path(args.root).resolve() if args.root else PROJECT_ROOT
    runtime_json = (
        pathlib.Path(args.runtime_json) if args.runtime_json else root / ".agents" / "runtime.json"
    )
    reports_dir = (
        pathlib.Path(args.reports_dir)
        if args.reports_dir
        else root / ".agents" / "ops" / "cache_reports"
    )

    try:
        raw_runtime, cfg_warn = load_runtime_raw(runtime_json, verbose=args.verbose)
        cache_cfg = extract_cache_section(raw_runtime)
        allowed = int(cache_cfg.get("cold_prefix_breaks_allowed", 0) or 0)

        # Statik prefix listesi: SSOT (runtime.json cache.static_prefix_files)
        # varsa o kazanır; yoksa aracın varsayılan listesi kullanılır.
        ssot_globs = cache_cfg.get("static_prefix_files")
        if isinstance(ssot_globs, list) and ssot_globs and all(isinstance(g, str) for g in ssot_globs):
            prefix_globs = list(ssot_globs)
            prefix_source = "runtime.json (cache.static_prefix_files)"
        else:
            prefix_globs = list(STATIC_PREFIX_GLOBS)
            prefix_source = "aracın varsayılan listesi"

        results: List[Dict[str, Any]] = []
        export_errors: List[str] = []

        if args.export_file:
            for ef_path in args.export_file:
                ef = pathlib.Path(ef_path)
                try:
                    data = json.loads(ef.read_text(encoding="utf-8-sig"))
                except Exception as exc:
                    export_errors.append(f"dışa aktarım dosyası okunamadı: {ef} ({exc})")
                    continue
                sid = data.get("id") or (data.get("info") or {}).get("id") or ef.stem
                results.append(
                    analyze_export_data(data, session_id=str(sid), runtime_cfg=raw_runtime, export_method="file")
                )
        elif args.session:
            data, method = export_session(args.session, verbose=args.verbose)
            results.append(
                analyze_export_data(data, session_id=args.session, runtime_cfg=raw_runtime, export_method=method)
            )
        else:
            sids = list_active_sessions(verbose=args.verbose)
            if not sids:
                _log("[uyarı] Aktif oturum yok; yalnız statik prefix lint yürütülecek.")
            for sid in sids:
                try:
                    data, method = export_session(sid, verbose=args.verbose)
                    results.append(
                        analyze_export_data(data, session_id=sid, runtime_cfg=raw_runtime, export_method=method)
                    )
                except CacheAuditError as exc:
                    export_errors.append(str(exc))
                    continue

        if args.session is None and not args.export_file and export_errors and not results:
            raise CacheAuditError("Hiçbir aktif oturum dışa aktarılamadı: " + " | ".join(export_errors), EXIT_INVALID)

        total_in = sum(r["sum_input"] for r in results)
        total_cr = sum(r["sum_cache_read"] for r in results)
        total_cw = sum(r["sum_cache_write"] for r in results)
        total_out = sum(r["sum_output"] for r in results)
        t2_cr = sum(r["turn2plus_cache_read"] for r in results)
        t2_den = sum(r["turn2plus_denom"] for r in results)
        cold_total = sum(r["cold_prefix_breaks"] for r in results)

        agg = {
            "session_count": len(results),
            "sum_input": total_in,
            "sum_cache_read": total_cr,
            "sum_cache_write": total_cw,
            "sum_output": total_out,
            "hit_ratio": (total_cr / (total_in + total_cr)) if (total_in + total_cr) > 0 else 0.0,
            "turn2plus_hit_ratio": (t2_cr / t2_den) if t2_den > 0 else 0.0,
            "cold_prefix_breaks": cold_total,
        }

        lint = check_static_prefix_files(root, prefix_globs, verbose=args.verbose)
        lint["source"] = prefix_source
        findings_count = len(lint["findings"])

        gate_exit = EXIT_OK if (cold_total <= allowed and findings_count == 0) else EXIT_FAIL
        gate = {
            "cold_prefix_breaks": cold_total,
            "cold_prefix_breaks_allowed": allowed,
            "static_prefix_findings": findings_count,
            "result": "PASS" if gate_exit == EXIT_OK else "FAIL",
            "exit_code": gate_exit,
        }

        cache_after, baseline_notes = update_baseline(
            raw_runtime,
            cache_cfg,
            current={"turn2plus_hit_ratio": agg["turn2plus_hit_ratio"], "overall_hit_ratio": agg["hit_ratio"],
                     "turn2plus_denom": t2_den},
            no_write=args.no_baseline_write,
            runtime_json=runtime_json,
        )
        if cfg_warn:
            baseline_notes.insert(0, f"UYARI: {cfg_warn}")

        reports_dir.mkdir(parents=True, exist_ok=True)
        stamp = dt.datetime.now().strftime("%Y%m%d_%H%M%S")
        report_json = reports_dir / f"cache_report_{stamp}.json"
        report_md = reports_dir / f"cache_report_{stamp}.md"

        payload: Dict[str, Any] = {
            "tool": "ysiken-ops cache_audit.py",
            "generated_at": dt.datetime.now().astimezone().isoformat(timespec="seconds"),
            "root": str(root),
            "runtime_json": str(runtime_json),
            "sessions": results,
            "export_errors": export_errors,
            "aggregate": agg,
            "prefix_lint": lint,
            "gate": gate,
            "baseline": cache_after,
            "baseline_notes": baseline_notes,
            "report_json": str(report_json),
            "report_md": str(report_md),
        }

        md_text = build_md_report(payload)
        atomic_write_json(report_json, payload)
        report_md.write_text(md_text + "\n", encoding="utf-8", newline="\n")

        if args.json:
            print(json.dumps(payload, ensure_ascii=False, indent=2))
        print_summary(payload, verbose=args.verbose)
        return gate_exit
    except CacheAuditError as exc:
        print(f"HATA: {exc}", file=sys.stderr)
        return exc.exit_code
    except KeyboardInterrupt:
        print("HATA: kullanıcı iptali.", file=sys.stderr)
        return EXIT_INVALID


if __name__ == "__main__":
    sys.exit(main())
