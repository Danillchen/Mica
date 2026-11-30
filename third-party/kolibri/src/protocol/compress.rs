use super::{Error, MAX_BODY};
use std::io::Read;

fn bounded(reader: impl Read) -> Result<Vec<u8>, Error> {
    let mut out = Vec::new();
    reader.take(MAX_BODY as u64 + 1).read_to_end(&mut out).map_err(|_| Error)?;
    if out.len() > MAX_BODY { return Err(Error); }
    Ok(out)
}

pub fn decompress(src: &[u8]) -> Result<Vec<u8>, Error> {
    if src.starts_with(&[0x28, 0xb5, 0x2f, 0xfd]) {
        let mut decoder = zstd::stream::read::Decoder::new(src).map_err(|_| Error)?;
        decoder.window_log_max(25).map_err(|_| Error)?;
        return bounded(decoder);
    }
    if src.starts_with(&[4, 0x22, 0x4d, 0x18]) {
        // Permit standard LZ4 frame block sizes (64 KiB through 4 MiB).
        if !matches!(src.get(5).map(|b| (b >> 4) & 7), Some(4..=7)) { return Err(Error); }
        check_frame(src)?;
        return bounded(lz4_flex::frame::FrameDecoder::new(src));
    }
    let mut capacity = 64 * 1024;
    loop {
        let mut out = vec![0; capacity];
        match lz4_flex::block::decompress_into(src, &mut out) {
            Ok(n) => { out.truncate(n); return Ok(out); }
            Err(lz4_flex::block::DecompressError::OutputTooSmall { .. }) if capacity < MAX_BODY => {
                capacity = (capacity * 2).min(MAX_BODY);
            }
            Err(_) => return Err(Error),
        }
    }
}


fn check_frame(src: &[u8]) -> Result<(), Error> {
    let flags = *src.get(4).ok_or(Error)?;
    // Both linked and independent blocks; reject dictionaries and reserved bits.
    if flags & 0xc3 != 0x40 { return Err(Error); }
    let max_block = match src.get(5).map(|b| (b >> 4) & 7) {
        Some(4) => 64 * 1024,
        Some(5) => 256 * 1024,
        Some(6) => 1024 * 1024,
        Some(7) => 4 * 1024 * 1024,
        _ => return Err(Error),
    };
    let mut offset: usize = if flags & 8 != 0 { 15 } else { 7 };
    if flags & 8 != 0 {
        let size = u64::from_le_bytes(src.get(6..14).ok_or(Error)?.try_into().map_err(|_| Error)?);
        if size > MAX_BODY as u64 { return Err(Error); }
    }
    loop {
        let end = offset.checked_add(4).ok_or(Error)?;
        let block = u32::from_le_bytes(src.get(offset..end).ok_or(Error)?.try_into().map_err(|_| Error)?);
        offset = end;
        if block == 0 {
            let checksum = if flags & 4 == 0 { 0 } else { 4 };
            return if src.len().checked_sub(offset) == Some(checksum) { Ok(()) } else { Err(Error) };
        }
        let length = (block & 0x7fff_ffff) as usize;
        if length == 0 || length > max_block { return Err(Error); }
        offset = offset.checked_add(length).ok_or(Error)?;
        if flags & 16 != 0 { offset = offset.checked_add(4).ok_or(Error)?; }
    }
}
