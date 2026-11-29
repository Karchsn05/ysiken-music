use crate::buffer::flat_store::FlatSongRecord;
use nucleo_matcher::{Config, Matcher, Utf32Str};
use std::cell::RefCell;
use std::collections::HashSet;

thread_local! {
    static LOCAL_MATCHER: RefCell<Matcher> = RefCell::new(Matcher::new(Config::DEFAULT));
    static TARGET_UTF32_BUF: RefCell<Vec<char>> = RefCell::new(Vec::with_capacity(512));
    static NORM_TITLE_BUF: RefCell<String> = RefCell::new(String::with_capacity(256));
    static NORM_ARTIST_BUF: RefCell<String> = RefCell::new(String::with_capacity(256));
    static COMBINED_BUF: RefCell<String> = RefCell::new(String::with_capacity(512));
    static REV_COMBINED_BUF: RefCell<String> = RefCell::new(String::with_capacity(512));
}

/// Normalizes text into a reusable buffer, supporting Turkish locale and preserving
/// international scripts (Cyrillic, Korean, Japanese, Chinese, Arabic, Greek, etc.).
pub fn normalize_turkish_into(input: &str, out: &mut String) {
    out.clear();
    let mut prev_is_space = true;

    for c in input.chars() {
        if c == '\'' || c == '’' || c == '‘' {
            continue; // Kesme işaretlerini atlayıp kelime bütünlüğünü korur
        }
        let is_space = match c {
            'I' | 'ı' | 'İ' | 'i' => {
                out.push('i');
                false
            }
            'Ö' | 'ö' => {
                out.push('o');
                false
            }
            'Ü' | 'ü' => {
                out.push('u');
                false
            }
            'Ş' | 'ş' => {
                out.push('s');
                false
            }
            'Ç' | 'ç' => {
                out.push('c');
                false
            }
            'Ğ' | 'ğ' => {
                out.push('g');
                false
            }
            'Â' | 'â' | 'á' | 'à' | 'ä' | 'ã' | 'Á' | 'À' | 'Ä' | 'Ã' => {
                out.push('a');
                false
            }
            'Î' | 'î' | 'í' | 'ì' | 'ï' | 'Í' | 'Ì' | 'Ï' => {
                out.push('i');
                false
            }
            'Û' | 'û' | 'ú' | 'ù' | 'Ú' | 'Ù' => {
                out.push('u');
                false
            }
            'é' | 'è' | 'ê' | 'ë' | 'É' | 'È' | 'Ê' | 'Ë' => {
                out.push('e');
                false
            }
            'ó' | 'ò' | 'ô' | 'õ' | 'Ó' | 'Ò' | 'Ô' | 'Õ' => {
                out.push('o');
                false
            }
            // Kiril, Korece Hangul, Japonca, Arapça, Yunanca ve diğer tüm alfabeler korunur
            c if c.is_alphanumeric() => {
                for lc in c.to_lowercase() {
                    out.push(lc);
                }
                false
            }
            _ => true,
        };

        if is_space {
            if !prev_is_space {
                out.push(' ');
                prev_is_space = true;
            }
        } else {
            prev_is_space = false;
        }
    }

    if out.ends_with(' ') {
        out.pop();
    }
}

/// Turkish locale-aware text normalization matching Kotlin's SearchRanker.normalize()
pub fn normalize_turkish(input: &str) -> String {
    let mut out = String::with_capacity(input.len());
    normalize_turkish_into(input, &mut out);
    out
}

/// Tek seferlik derlenmiş arama sorgusu: her aday şarkıda split ve regex tekrarlarını sıfırlar.
pub struct PreparedQuery<'a> {
    pub raw_clean: &'a str,
    pub tokens: Vec<&'a str>,
    pub has_cover: bool,
    pub has_karaoke: bool,
    pub has_playback: bool,
    pub has_loop: bool,
    pub has_saat: bool,
    pub has_hour: bool,
    pub has_remix: bool,
    pub has_canli: bool,
    pub has_live: bool,
    pub has_konser: bool,
}

impl<'a> PreparedQuery<'a> {
    pub fn new(clean_query: &'a str) -> Self {
        let tokens: Vec<&str> = clean_query
            .split(' ')
            .filter(|t| t.encode_utf16().count() > 1)
            .collect();
        Self {
            raw_clean: clean_query,
            tokens,
            has_cover: clean_query.contains("cover"),
            has_karaoke: clean_query.contains("karaoke"),
            has_playback: clean_query.contains("playback"),
            has_loop: clean_query.contains("loop"),
            has_saat: clean_query.contains("saat"),
            has_hour: clean_query.contains("hour"),
            has_remix: clean_query.contains("remix"),
            has_canli: clean_query.contains("canli"),
            has_live: clean_query.contains("live"),
            has_konser: clean_query.contains("konser"),
        }
    }
}

/// Sıfır-tahsisatlı iç skorlama fonksiyonu: thread-local tamponları kullanır.
pub fn score_song_prepared(
    query: &PreparedQuery,
    song: &FlatSongRecord,
    q_utf32: Utf32Str,
) -> i32 {
    score_song_prepared_with_filter_score(query, song, q_utf32).1
}

fn score_song_prepared_with_filter_score(
    query: &PreparedQuery,
    song: &FlatSongRecord,
    q_utf32: Utf32Str,
) -> (i32, i32) {
    NORM_TITLE_BUF.with(|t_cell| {
        NORM_ARTIST_BUF.with(|a_cell| {
            COMBINED_BUF.with(|c_cell| {
                REV_COMBINED_BUF.with(|rc_cell| {
                    let mut norm_title = t_cell.borrow_mut();
                    let mut norm_artist = a_cell.borrow_mut();
                    let mut combined = c_cell.borrow_mut();
                    let mut rev_combined = rc_cell.borrow_mut();

                    normalize_turkish_into(song.title, &mut norm_title);
                    normalize_turkish_into(song.artist, &mut norm_artist);

                    let mut score = 0i32;

                    let matching_in_title = if !query.tokens.is_empty() {
                        query.tokens
                            .iter()
                            .filter(|&t| norm_title.contains(t))
                            .count()
                    } else {
                        0
                    };

                    let matching_in_both = if !query.tokens.is_empty() {
                        query.tokens
                            .iter()
                            .filter(|&t| norm_title.contains(t) || norm_artist.contains(t))
                            .count()
                    } else {
                        0
                    };

                    // 1. Topic Kanalı & Sanatçı Rozeti
                    let has_relevance = query.tokens.is_empty() || matching_in_both > 0 || norm_title.contains(query.raw_clean);
                    if has_relevance {
                        if song.is_topic() || song.artist.ends_with(" - Topic") || song.title.contains("- Topic") {
                            score += 100;
                        }
                        if song.is_official_album() {
                            score += 100;
                        }
                        if song.is_artist_uc() {
                            score += 30;
                        }
                        if song.is_song_kind() {
                            score += 80;
                        }
                    }

                    // 2. Süre Filtresi (<60 sn Shorts/teaser, >12 dk konser/loop)
                    let dur = song.duration_sec;
                    if dur >= 1 && dur < 60 {
                        score -= 500;
                    } else if dur > 720 {
                        score -= 500;
                    } else if dur >= 60 && dur <= 720 {
                        score += 30;
                    }

                    // 3. Tam İsim & Kelime Eşleşmesi
                    combined.clear();
                    combined.push_str(&norm_artist);
                    combined.push(' ');
                    combined.push_str(&norm_title);

                    rev_combined.clear();
                    rev_combined.push_str(&norm_title);
                    rev_combined.push(' ');
                    rev_combined.push_str(&norm_artist);

                    if *norm_title == query.raw_clean || *combined == query.raw_clean || *rev_combined == query.raw_clean {
                        score += 150;
                    } else if *norm_artist == query.raw_clean {
                        score += 150;
                    } else if norm_title.starts_with(query.raw_clean) {
                        score += 80;
                    } else if norm_title.contains(query.raw_clean) {
                        score += 50;
                    }

                    if !query.tokens.is_empty() {
                        if matching_in_both == query.tokens.len() {
                            score += 100;
                        } else {
                            score += ((matching_in_both as f64 / query.tokens.len() as f64) * 50.0) as i32;
                        }

                        if matching_in_title == query.tokens.len() {
                            score += 60;
                        }
                    }

                    // 4. İstenmeyen Gürültü Cezaları
                    if !query.has_cover && (norm_title.contains("cover") || norm_artist.contains("cover")) {
                        score -= 250;
                    }
                    if !query.has_karaoke && !query.has_playback {
                        if norm_title.contains("karaoke") || norm_title.contains("playback") || norm_title.contains("enstrumantal") {
                            score -= 250;
                        }
                    }
                    if !query.has_loop && !query.has_saat && !query.has_hour {
                        if norm_title.contains("1 saat") || norm_title.contains("1 hour")
                            || norm_title.contains("10 saat") || norm_title.contains("10 hour")
                            || norm_title.contains("loop")
                        {
                            score -= 400;
                        }
                    }
                    if !query.has_remix && (norm_title.contains("remix") || norm_title.contains("bass boosted") || norm_title.contains("slowed")) {
                        score -= 100;
                    }
                    if !query.has_canli && !query.has_live && !query.has_konser {
                        if norm_title.contains("canli konser") || norm_title.contains("live at") || norm_title.contains("live in") || norm_title.contains("konseri") {
                            score -= 150;
                        }
                    }

                    // 5. Dinlenme Sayısı Desteği (log10)
                    if song.play_count > 0 {
                        let base = (song.play_count as f64).max(10.0);
                        let boost = (base.log10() * 4.0) as i32;
                        score += boost.clamp(0, 35);
                    }

                    let filter_score = score;
                    let mut ranking_score = score;

                    // Keep filtering identical to Kotlin fallback; fuzzy matching only affects order.
                    TARGET_UTF32_BUF.with(|target_buf_cell| {
                        let mut target_buf = target_buf_cell.borrow_mut();
                        let t_utf32 = Utf32Str::new(&combined, &mut *target_buf);

                        LOCAL_MATCHER.with(|matcher_cell| {
                            let mut matcher = matcher_cell.borrow_mut();
                            if let Some(fuzzy_score) = matcher.fuzzy_match(t_utf32, q_utf32) {
                                let bonus = ((fuzzy_score as f32 / 1000.0) * 35.0).min(35.0) as i32;
                                ranking_score += bonus;
                            }
                        });
                    });

                    (filter_score, ranking_score)
                })
            })
        })
    })
}

/// Ported SearchRanker scoring engine with Nucleo-matcher SIMD bonus (backward-compatible API)
pub fn score_song(clean_query: &str, song: &FlatSongRecord, matcher: &mut Matcher) -> i32 {
    let prepared = PreparedQuery::new(clean_query);
    let mut q_buf = Vec::new();
    let q_utf32 = Utf32Str::new(clean_query, &mut q_buf);

    let norm_title = normalize_turkish(song.title);
    let norm_artist = normalize_turkish(song.artist);

    let mut score = 0i32;

    let matching_in_title = if !prepared.tokens.is_empty() {
        prepared.tokens.iter().filter(|&t| norm_title.contains(t)).count()
    } else {
        0
    };

    let matching_in_both = if !prepared.tokens.is_empty() {
        prepared.tokens.iter().filter(|&t| norm_title.contains(t) || norm_artist.contains(t)).count()
    } else {
        0
    };

    let has_relevance = prepared.tokens.is_empty() || matching_in_both > 0 || norm_title.contains(clean_query);
    if has_relevance {
        if song.is_topic() || song.artist.ends_with(" - Topic") || song.title.contains("- Topic") {
            score += 100;
        }
        if song.is_official_album() {
            score += 100;
        }
        if song.is_artist_uc() {
            score += 30;
        }
        if song.is_song_kind() {
            score += 80;
        }
    }

    let dur = song.duration_sec;
    if dur >= 1 && dur < 60 {
        score -= 500;
    } else if dur > 720 {
        score -= 500;
    } else if dur >= 60 && dur <= 720 {
        score += 30;
    }

    let combined = format!("{} {}", norm_artist, norm_title);
    let rev_combined = format!("{} {}", norm_title, norm_artist);

    if norm_title == clean_query || combined == clean_query || rev_combined == clean_query {
        score += 150;
    } else if norm_artist == clean_query {
        score += 150;
    } else if norm_title.starts_with(clean_query) {
        score += 80;
    } else if norm_title.contains(clean_query) {
        score += 50;
    }

    if !prepared.tokens.is_empty() {
        if matching_in_both == prepared.tokens.len() {
            score += 100;
        } else {
            score += ((matching_in_both as f64 / prepared.tokens.len() as f64) * 50.0) as i32;
        }

        if matching_in_title == prepared.tokens.len() {
            score += 60;
        }
    }

    let mut target_buf = Vec::new();
    let t_utf32 = Utf32Str::new(&combined, &mut target_buf);

    if let Some(fuzzy_score) = matcher.fuzzy_match(t_utf32, q_utf32) {
        let bonus = ((fuzzy_score as f32 / 1000.0) * 35.0).min(35.0) as i32;
        score += bonus;
    }

    if !prepared.has_cover && (norm_title.contains("cover") || norm_artist.contains("cover")) {
        score -= 250;
    }
    if !prepared.has_karaoke && !prepared.has_playback {
        if norm_title.contains("karaoke") || norm_title.contains("playback") || norm_title.contains("enstrumantal") {
            score -= 250;
        }
    }
    if !prepared.has_loop && !prepared.has_saat && !prepared.has_hour {
        if norm_title.contains("1 saat") || norm_title.contains("1 hour")
            || norm_title.contains("10 saat") || norm_title.contains("10 hour")
            || norm_title.contains("loop")
        {
            score -= 400;
        }
    }
    if !prepared.has_remix && (norm_title.contains("remix") || norm_title.contains("bass boosted") || norm_title.contains("slowed")) {
        score -= 100;
    }
    if !prepared.has_canli && !prepared.has_live && !prepared.has_konser {
        if norm_title.contains("canli konser") || norm_title.contains("live at") || norm_title.contains("live in") || norm_title.contains("konseri") {
            score -= 150;
        }
    }

    if song.play_count > 0 {
        let base = (song.play_count as f64).max(10.0);
        let boost = (base.log10() * 4.0) as i32;
        score += boost.clamp(0, 35);
    }

    score
}

/// Ranks a batch of song records: scores, filters noise (< -150), and returns sorted indices.
/// Achieves 0 heap allocations per candidate song using PreparedQuery and thread-local slabs.
pub fn rank_records(clean_query: &str, records: &[FlatSongRecord]) -> Vec<(usize, i32)> {
    if records.is_empty() {
        return Vec::new();
    }

    // Deduplicate by video_id preserving first occurrence
    let mut seen_ids = HashSet::with_capacity(records.len());
    let mut unique_indices = Vec::with_capacity(records.len());

    for (idx, rec) in records.iter().enumerate() {
        if seen_ids.insert(rec.video_id) {
            unique_indices.push(idx);
        }
    }

    if clean_query.trim().is_empty() {
        return unique_indices.into_iter().map(|idx| (idx, 0)).collect();
    }

    let prepared = PreparedQuery::new(clean_query);
    let mut query_buf = Vec::new();
    let q_utf32 = Utf32Str::new(clean_query, &mut query_buf);

    let mut scored: Vec<(usize, i32, i32)> = unique_indices
        .into_iter()
        .filter(|&idx| has_query_relevance(clean_query, &prepared, &records[idx], q_utf32))
        .map(|idx| {
            let (filter_score, ranking_score) =
                score_song_prepared_with_filter_score(&prepared, &records[idx], q_utf32);
            (idx, ranking_score, filter_score)
        })
        .collect();

    let has_quality = scored.iter().any(|&(_, _, score)| score > 50);
    if has_quality {
        scored.retain(|&(idx, _, score)| score >= -150 || matches_query(clean_query, &records[idx]));
    }

    scored.sort_by(|a, b| b.1.cmp(&a.1));
    scored.into_iter().map(|(idx, score, _)| (idx, score)).collect()
}

const FUZZY_RELEVANCE_MIN_QUERY_CHARS: usize = 3;
const FUZZY_RELEVANCE_SCORE_PER_CHAR: usize = 20;

fn has_query_relevance(
    clean_query: &str,
    prepared: &PreparedQuery,
    song: &FlatSongRecord,
    q_utf32: Utf32Str,
) -> bool {
    NORM_TITLE_BUF.with(|t_cell| {
        NORM_ARTIST_BUF.with(|a_cell| {
            COMBINED_BUF.with(|c_cell| {
                REV_COMBINED_BUF.with(|rc_cell| {
                    let mut norm_title = t_cell.borrow_mut();
                    let mut norm_artist = a_cell.borrow_mut();
                    normalize_turkish_into(song.title, &mut norm_title);
                    normalize_turkish_into(song.artist, &mut norm_artist);

                    if norm_title.contains(clean_query) || norm_artist.contains(clean_query) {
                        return true;
                    }
                    let matching_in_both = if !prepared.tokens.is_empty() {
                        prepared
                            .tokens
                            .iter()
                            .filter(|&&t| norm_title.contains(t) || norm_artist.contains(t))
                            .count()
                    } else {
                        0
                    };
                    if matching_in_both > 0
                        || matches_query_normalized(clean_query, &norm_title, &norm_artist)
                    {
                        return true;
                    }

                    let query_char_len = clean_query.chars().count();
                    if query_char_len < FUZZY_RELEVANCE_MIN_QUERY_CHARS {
                        return false;
                    }

                    let min_fuzzy_score = (FUZZY_RELEVANCE_SCORE_PER_CHAR * query_char_len)
                        .min(u16::MAX as usize) as u16;

                    let mut combined = c_cell.borrow_mut();
                    combined.clear();
                    combined.push_str(&norm_artist);
                    combined.push(' ');
                    combined.push_str(&norm_title);

                    let mut rev_combined = rc_cell.borrow_mut();
                    rev_combined.clear();
                    rev_combined.push_str(&norm_title);
                    rev_combined.push(' ');
                    rev_combined.push_str(&norm_artist);

                    TARGET_UTF32_BUF.with(|target_buf_cell| {
                        let mut target_buf = target_buf_cell.borrow_mut();
                        LOCAL_MATCHER.with(|matcher_cell| {
                            let mut matcher = matcher_cell.borrow_mut();
                            let t_utf32 = Utf32Str::new(&combined, &mut *target_buf);
                            if matcher
                                .fuzzy_match(t_utf32, q_utf32)
                                .is_some_and(|score| score >= min_fuzzy_score)
                            {
                                return true;
                            }
                            let rt_utf32 = Utf32Str::new(&rev_combined, &mut *target_buf);
                            matcher
                                .fuzzy_match(rt_utf32, q_utf32)
                                .is_some_and(|score| score >= min_fuzzy_score)
                        })
                    })
                })
            })
        })
    })
}

fn matches_query_normalized(clean_query: &str, norm_title: &str, norm_artist: &str) -> bool {
    // Kotlin SearchRanker.matchesQuery: normTitle.length > 2 && cleanQuery.contains(normTitle)
    // (String.length = UTF-16 code unit; Rust karşılığı encode_utf16().count())
    if norm_title.contains(clean_query)
        || (norm_title.encode_utf16().count() > 2 && clean_query.contains(norm_title))
    {
        return true;
    }
    let tokens: Vec<&str> = clean_query
        .split(' ')
        .filter(|token| token.encode_utf16().count() > 2)
        .collect();
    if tokens.is_empty() {
        return false;
    }
    let match_count = tokens
        .iter()
        .filter(|&&token| norm_title.contains(token) || norm_artist.contains(token))
        .count();
    match_count >= (tokens.len() + 1) / 2
}

fn matches_query(clean_query: &str, song: &FlatSongRecord) -> bool {
    let norm_title = normalize_turkish(song.title);
    let norm_artist = normalize_turkish(song.artist);
    matches_query_normalized(clean_query, &norm_title, &norm_artist)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::buffer::flat_store::{
        FLAG_IS_ARTIST_UC, FLAG_IS_OFFICIAL_ALBUM, FLAG_IS_SONG_KIND, FLAG_IS_TOPIC,
    };

    fn record<'a>(title: &'a str, artist: &'a str, duration_sec: u32, flags: u32) -> FlatSongRecord<'a> {
        FlatSongRecord {
            video_id: title,
            title,
            artist,
            duration_sec,
            play_count: 1_000_000,
            flags,
        }
    }

    #[test]
    fn normalization_preserves_non_latin_and_matches_turkish_fallback_rules() {
        assert_eq!(normalize_turkish("Ulaş'a AĞIT"), "ulasa agit");
        assert_eq!(normalize_turkish("Привет 世界 안녕"), "привет 世界 안녕");
        assert_eq!(normalize_turkish("ÇAĞRI ÖĞÜN"), "cagri ogun");
        assert_eq!(normalize_turkish("𐐀東京 𝄞"), "𐐨東京");
        assert_eq!(normalize_turkish("A²"), "a²");
    }

    #[test]
    fn prepared_query_uses_kotlin_utf16_token_lengths() {
        assert!(PreparedQuery::new("世").tokens.is_empty());
        assert_eq!(PreparedQuery::new("世界").tokens, ["世界"]);
        assert_eq!(PreparedQuery::new("𐐀").tokens, ["𐐀"]);
    }

    #[test]
    fn query_match_threshold_uses_kotlin_utf16_token_lengths() {
        let song = record("track", "a𐐀", 240, 0);
        assert!(matches_query("a𐐨", &song));
    }

    #[test]
    fn fuzzy_bonus_does_not_change_fallback_quality_filtering() {
        let clean_query = "ab";
        let query = PreparedQuery::new(clean_query);
        let mut query_buf = Vec::new();
        let q_utf32 = Utf32Str::new(clean_query, &mut query_buf);
        let mut candidate = record(
            "remix",
            "ab - Topic",
            900,
            FLAG_IS_TOPIC | FLAG_IS_OFFICIAL_ALBUM | FLAG_IS_ARTIST_UC | FLAG_IS_SONG_KIND,
        );
        candidate.play_count = 1_000_000_000;
        let (filter_score, ranking_score) =
            score_song_prepared_with_filter_score(&query, &candidate, q_utf32);
        assert!(filter_score <= -150);
        assert!(ranking_score > filter_score);

        let quality_result = record("ab song", "artist", 240, FLAG_IS_OFFICIAL_ALBUM | FLAG_IS_SONG_KIND);
        let ranked = rank_records(clean_query, &[candidate.clone(), quality_result]);
        assert_eq!(ranked.iter().map(|&(index, _)| index).collect::<Vec<_>>(), [1]);
    }

    #[test]
    fn matching_rare_results_survive_quality_noise_filter() {
        let records = [
            record("Ulaş'a Ağıt (Canlı Konser)", "Grup Yorum", 900, 0),
            record("Popular Studio Song", "Known Artist", 240, 1 << 1 | 1 << 3),
        ];
        let ranked = rank_records("ulasa agit", &records);
        assert!(ranked.iter().any(|&(idx, _)| idx == 0));
    }

    #[test]
    fn zero_match_gibberish_query_returns_empty_vector() {
        let records = [
            record(
                "Popular Studio Song",
                "Known Artist - Topic",
                240,
                FLAG_IS_TOPIC | FLAG_IS_OFFICIAL_ALBUM | FLAG_IS_ARTIST_UC | FLAG_IS_SONG_KIND,
            ),
            record("Ulaş'a Ağıt", "Grup Yorum", 210, FLAG_IS_OFFICIAL_ALBUM | FLAG_IS_SONG_KIND),
            record("Kuzu Kuzu", "Tarkan", 234, FLAG_IS_OFFICIAL_ALBUM | FLAG_IS_SONG_KIND),
        ];
        let ranked = rank_records("zzzzxxxx1234", &records);
        assert!(ranked.is_empty());
    }

    #[test]
    fn fuzzy_typo_query_preserves_strong_nucleo_match_and_rejects_weak_scatter() {
        let records = [
            record("Kuzu Kuzu", "Tarkan", 234, FLAG_IS_OFFICIAL_ALBUM | FLAG_IS_SONG_KIND),
            record("Unrelated Track", "Other Artist", 210, FLAG_IS_OFFICIAL_ALBUM | FLAG_IS_SONG_KIND),
            record("The Amazing Art Of Rock And Roll", "Band", 220, FLAG_IS_OFFICIAL_ALBUM | FLAG_IS_SONG_KIND),
        ];
        let ranked = rank_records("tarkn", &records);
        assert_eq!(ranked.iter().map(|&(idx, _)| idx).collect::<Vec<_>>(), vec![0]);

        let rev_ranked = rank_records("kzu tarkn", &records);
        assert_eq!(rev_ranked.iter().map(|&(idx, _)| idx).collect::<Vec<_>>(), vec![0]);
    }

    #[test]
    fn matches_query_enforces_kotlin_short_title_threshold() {
        // Kotlin SearchRanker: normTitle.length > 2 && cleanQuery.contains(normTitle)
        // 2 UTF-16 code unit'lık başlık eşiğin altında kalır → eşleşmez.
        let short_song = record("ab", "Artist", 210, 0);
        assert!(!matches_query("xab", &short_song));

        // 3 UTF-16 code unit'lık başlık eşiği geçer → ters içerim eşleşir.
        let long_song = record("abc", "Artist", 210, 0);
        assert!(matches_query("xabc", &long_song));
    }
}
