use byteorder::{ByteOrder, LittleEndian};
use std::collections::HashMap;

pub const WIRE_MAGIC: [u8; 4] = [b'Y', b'S', b'K', b'N'];
pub const WIRE_VERSION: u16 = 1;

pub const FLAG_IS_TOPIC: u32 = 1 << 0;
pub const FLAG_IS_OFFICIAL_ALBUM: u32 = 1 << 1;
pub const FLAG_IS_ARTIST_UC: u32 = 1 << 2;
pub const FLAG_IS_SONG_KIND: u32 = 1 << 3;
pub const FLAG_IS_VIDEO: u32 = 1 << 4;

/// Borrowed zero-copy view of a single serialized Song record.
#[derive(Debug, Clone)]
pub struct FlatSongRecord<'a> {
    pub video_id: &'a str,
    pub title: &'a str,
    pub artist: &'a str,
    pub duration_sec: u32,
    pub play_count: u64,
    pub flags: u32,
}

impl<'a> FlatSongRecord<'a> {
    #[inline(always)]
    pub fn is_topic(&self) -> bool {
        (self.flags & FLAG_IS_TOPIC) != 0
    }

    #[inline(always)]
    pub fn is_official_album(&self) -> bool {
        (self.flags & FLAG_IS_OFFICIAL_ALBUM) != 0
    }

    #[inline(always)]
    pub fn is_artist_uc(&self) -> bool {
        (self.flags & FLAG_IS_ARTIST_UC) != 0
    }

    #[inline(always)]
    pub fn is_song_kind(&self) -> bool {
        (self.flags & FLAG_IS_SONG_KIND) != 0
    }
}

/// Zero-copy parser over a DirectByteBuffer byte slice.
pub struct FlatSongReader<'a> {
    data: &'a [u8],
    song_count: usize,
    offsets_start: usize,
    records_start: usize,
}

impl<'a> FlatSongReader<'a> {
    pub fn parse(data: &'a [u8]) -> Result<Self, &'static str> {
        if data.len() < 16 {
            return Err("Buffer too small for wire header");
        }
        if &data[0..4] != &WIRE_MAGIC {
            return Err("Invalid magic header");
        }
        let version = LittleEndian::read_u16(&data[4..6]);
        if version != WIRE_VERSION {
            return Err("Unsupported wire format version");
        }

        let song_count = LittleEndian::read_u32(&data[8..12]) as usize;
        let offsets_start = 16usize;
        let records_start = song_count
            .checked_mul(4)
            .and_then(|n| offsets_start.checked_add(n))
            .ok_or("Offset table overflow")?;

        if data.len() < records_start {
            return Err("Buffer truncated before record section");
        }

        Ok(Self {
            data,
            song_count,
            offsets_start,
            records_start,
        })
    }

    #[inline(always)]
    pub fn count(&self) -> usize {
        self.song_count
    }

    pub fn get(&self, index: usize) -> Option<FlatSongRecord<'a>> {
        if index >= self.song_count {
            return None;
        }

        let offset_pos = index
            .checked_mul(4)
            .and_then(|n| self.offsets_start.checked_add(n))?;
        let offset_end = offset_pos.checked_add(4)?;
        if offset_end > self.data.len() {
            return None;
        }
        let rel_offset = LittleEndian::read_u32(&self.data[offset_pos..offset_end]) as usize;
        let mut cur = self.records_start.checked_add(rel_offset)?;

        let hdr_end = cur.checked_add(16)?;
        if hdr_end > self.data.len() {
            return None;
        }

        let flags = LittleEndian::read_u32(&self.data[cur..cur + 4]);
        cur += 4;
        let duration_sec = LittleEndian::read_u32(&self.data[cur..cur + 4]);
        cur += 4;
        let play_count = LittleEndian::read_u64(&self.data[cur..cur + 8]);
        cur = hdr_end;

        // video_id
        let vid_len_end = cur.checked_add(2)?;
        if vid_len_end > self.data.len() {
            return None;
        }
        let vid_len = LittleEndian::read_u16(&self.data[cur..vid_len_end]) as usize;
        cur = vid_len_end;
        let vid_end = cur.checked_add(vid_len)?;
        if vid_end > self.data.len() {
            return None;
        }
        let video_id = std::str::from_utf8(&self.data[cur..vid_end]).unwrap_or("");
        cur = vid_end;

        // title
        let title_len_end = cur.checked_add(2)?;
        if title_len_end > self.data.len() {
            return None;
        }
        let title_len = LittleEndian::read_u16(&self.data[cur..title_len_end]) as usize;
        cur = title_len_end;
        let title_end = cur.checked_add(title_len)?;
        if title_end > self.data.len() {
            return None;
        }
        let title = std::str::from_utf8(&self.data[cur..title_end]).unwrap_or("");
        cur = title_end;

        // artist
        let artist_len_end = cur.checked_add(2)?;
        if artist_len_end > self.data.len() {
            return None;
        }
        let artist_len = LittleEndian::read_u16(&self.data[cur..artist_len_end]) as usize;
        cur = artist_len_end;
        let artist_end = cur.checked_add(artist_len)?;
        if artist_end > self.data.len() {
            return None;
        }
        let artist = std::str::from_utf8(&self.data[cur..artist_end]).unwrap_or("");

        Some(FlatSongRecord {
            video_id,
            title,
            artist,
            duration_sec,
            play_count,
            flags,
        })
    }
}

/// Persistent Off-Heap Song Storage (owned heap in native memory, 0 JVM GC).
pub struct OffHeapSong {
    pub video_id: String,
    pub title: String,
    pub artist: String,
    pub duration_sec: u32,
    pub play_count: u64,
    pub flags: u32,
}

pub struct FlatSongStore {
    songs: Vec<OffHeapSong>,
    indices: HashMap<String, usize>,
}

impl FlatSongStore {
    pub fn new() -> Self {
        Self {
            songs: Vec::new(),
            indices: HashMap::new(),
        }
    }

    pub fn upsert_batch(&mut self, reader: &FlatSongReader) -> usize {
        let count = reader.count();
        self.songs.reserve(count);
        self.indices.reserve(count);
        for i in 0..count {
            if let Some(r) = reader.get(i) {
                if let Some(&index) = self.indices.get(r.video_id) {
                    let existing = &mut self.songs[index];
                    existing.title.clear();
                    existing.title.push_str(r.title);
                    existing.artist.clear();
                    existing.artist.push_str(r.artist);
                    existing.duration_sec = r.duration_sec;
                    existing.play_count = r.play_count;
                    existing.flags = r.flags;
                } else {
                    let index = self.songs.len();
                    self.songs.push(OffHeapSong {
                        video_id: r.video_id.to_string(),
                        title: r.title.to_string(),
                        artist: r.artist.to_string(),
                        duration_sec: r.duration_sec,
                        play_count: r.play_count,
                        flags: r.flags,
                    });
                    self.indices.insert(r.video_id.to_string(), index);
                }
            }
        }
        self.songs.len()
    }

    pub fn len(&self) -> usize {
        self.songs.len()
    }

    pub fn is_empty(&self) -> bool {
        self.songs.is_empty()
    }

    pub fn clear(&mut self) {
        self.songs.clear();
        self.indices.clear();
        self.songs.shrink_to_fit();
        self.indices.shrink_to_fit();
    }

    pub fn songs(&self) -> &[OffHeapSong] {
        &self.songs
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn serialized_songs(songs: &[(&str, &str, &str)]) -> Vec<u8> {
        let offsets_start = 16;
        let records_start = offsets_start + songs.len() * 4;
        let mut data = vec![0; records_start];
        data[0..4].copy_from_slice(&WIRE_MAGIC);
        LittleEndian::write_u16(&mut data[4..6], WIRE_VERSION);
        LittleEndian::write_u32(&mut data[8..12], songs.len() as u32);

        for (i, (video_id, title, artist)) in songs.iter().enumerate() {
            let rel_offset = (data.len() - records_start) as u32;
            LittleEndian::write_u32(
                &mut data[offsets_start + i * 4..offsets_start + (i + 1) * 4],
                rel_offset,
            );
            data.extend_from_slice(&0u32.to_le_bytes());
            data.extend_from_slice(&240u32.to_le_bytes());
            data.extend_from_slice(&1000u64.to_le_bytes());
            for text in [video_id, title, artist] {
                let bytes = text.as_bytes();
                data.extend_from_slice(&(bytes.len() as u16).to_le_bytes());
                data.extend_from_slice(bytes);
            }
        }
        data
    }

    #[test]
    fn upsert_updates_existing_records_and_handles_large_batches() {
        let initial: Vec<_> = (0..2_000)
            .map(|i| (format!("id-{i}"), format!("title-{i}"), "artist".to_owned()))
            .collect();
        let first_batch: Vec<_> = initial
            .iter()
            .map(|(id, title, artist)| (id.as_str(), title.as_str(), artist.as_str()))
            .collect();
        let bytes = serialized_songs(&first_batch);
        let reader = FlatSongReader::parse(&bytes).unwrap();
        let mut store = FlatSongStore::new();
        assert_eq!(store.upsert_batch(&reader), 2_000);

        let updates = serialized_songs(&[("id-1999", "updated", "new artist"), ("new-id", "new", "artist")]);
        let reader = FlatSongReader::parse(&updates).unwrap();
        assert_eq!(store.upsert_batch(&reader), 2_001);
        assert_eq!(store.songs()[1_999].title, "updated");
        assert_eq!(store.songs()[2_000].video_id, "new-id");

        store.clear();
        assert!(store.is_empty());
        assert_eq!(store.upsert_batch(&reader), 2);
    }

    #[test]
    fn get_rejects_overflowing_relative_offset() {
        let offsets_start = 16;
        let records_start = offsets_start + 4;
        let mut data = vec![0; records_start + 32];
        data[0..4].copy_from_slice(&WIRE_MAGIC);
        LittleEndian::write_u16(&mut data[4..6], WIRE_VERSION);
        LittleEndian::write_u32(&mut data[8..12], 1);
        LittleEndian::write_u32(&mut data[offsets_start..offsets_start + 4], u32::MAX);

        let reader = FlatSongReader::parse(&data).expect("header parse should succeed");
        assert_eq!(reader.count(), 1);
        assert!(reader.get(0).is_none(), "Must reject record with overflowing relative offset");
    }
}
