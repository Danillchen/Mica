use super::{compress, framing, packet, Error, HEADER};

#[cfg(test)]
pub fn normalize(frame: &[u8]) -> Result<Vec<u8>, Error> { normalize_traced(frame, |_| {}) }

pub fn normalize_traced(frame: &[u8], note: impl Fn(&str)) -> Result<Vec<u8>, Error> {
    let header: &[u8; HEADER] = frame.get(..HEADER).ok_or(Error)?.try_into().map_err(|_| Error)?;
    if header[0] != 10 || header[1] > 3 || framing::size(header)? != frame.len() { note("HEADER.INVALID"); return Err(Error); }
    let raw = &frame[HEADER..];
    let decoded;
    let body = if header[6] == 0 { raw } else {
        decoded = compress::decompress(raw).map_err(|_| { note("DECOMPRESS.INVALID_OR_LIMIT"); Error })?;
        note("DECOMPRESS.OK");
        &decoded
    };
    if header[6] == 0 { note("DECOMPRESS.UNCOMPRESSED"); }
    if !body.is_empty() { packet::validate_incoming(body).map_err(|_| { note("MSGPACK.INVALID_OR_LIMIT"); Error })?; }
    note("MSGPACK.OK");
    let mut out = Vec::with_capacity(HEADER + body.len());
    out.extend_from_slice(&header[..6]);
    out.extend_from_slice(&(body.len() as u32).to_be_bytes());
    out.extend_from_slice(body);
    Ok(out)
}

pub fn encode_with_cmd(cmd: u8, opcode: u16, payload: &[u8], seq: u16) -> Vec<u8> {
    let (body, flag): (Vec<u8>, u8) = if payload.len() < 32 {
        (payload.to_vec(), 0)
    } else {
        let compressed = lz4_flex::block::compress(payload);
        let flag = ((payload.len() / compressed.len().max(1)) + 1).min(255) as u8;
        if compressed.len() < payload.len() { (compressed, flag) } else { (payload.to_vec(), 0) }
    };

    let mut out = Vec::with_capacity(HEADER + body.len());
    out.push(10);
    out.push(cmd);
    out.extend_from_slice(&seq.to_be_bytes());
    out.extend_from_slice(&opcode.to_be_bytes());
    let packed_len = (((flag as u32) & 0xFF) << 24) | ((body.len() as u32) & 0x00FF_FFFF);
    out.extend_from_slice(&packed_len.to_be_bytes());
    out.extend_from_slice(&body);
    out
}


pub fn outgoing(frame: &[u8]) -> Result<Vec<u8>, Error> {
    let header: &[u8; HEADER] = frame.get(..HEADER).ok_or(Error)?.try_into().map_err(|_| Error)?;
    if frame.len() > 65536 || framing::size(header)? != frame.len() || header[0] != 10 || header[1] != 0 || header[6] != 0 {
        return Err(Error);
    }
    let body = &frame[HEADER..];
    if !body.is_empty() { packet::validate(body)?; }
    Ok(encode_with_cmd(0, u16::from_be_bytes([header[4],header[5]]), body,
        u16::from_be_bytes([header[2],header[3]])))
}
