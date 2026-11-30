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
        decoder.window_log_max(16).map_err(|_| Error)?;
        return bounded(decoder);
    }
    if src.starts_with(&[4, 0x22, 0x4d, 0x18]) {
        // Only the 64 KiB block-size class fits this transport's budget.
        if src.get(5).map(|b| (b >> 4) & 7) != Some(4) { return Err(Error); }
        check_frame(src)?;
        return bounded(lz4_flex::frame::FrameDecoder::new(src));
    }
    let mut out = vec![0; MAX_BODY];
    let n = lz4_flex::block::decompress_into(src, &mut out).map_err(|_| Error)?;
    out.truncate(n);
    Ok(out)
}


fn check_frame(src: &[u8]) -> Result<(), Error> {
    let flags = *src.get(4).ok_or(Error)?;
    // Independent blocks only. Reject dictionaries and unsupported header bits.
    if flags & 0xe3 != 0x60 { return Err(Error); }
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
        if length == 0 || length > 65536 { return Err(Error); }
        offset = offset.checked_add(length).ok_or(Error)?;
        if flags & 16 != 0 { offset = offset.checked_add(4).ok_or(Error)?; }
    }
}
