use super::{Error, HEADER, MAX_PACKET};
use tokio::io::{AsyncRead, AsyncReadExt};

pub fn size(header: &[u8; HEADER]) -> Result<usize, Error> {
    let payload = u32::from_be_bytes([0, header[7], header[8], header[9]]) as usize;
    HEADER.checked_add(payload).filter(|n| *n <= MAX_PACKET).ok_or(Error)
}

pub async fn read<R: AsyncRead + Unpin>(reader: &mut R, trace: &crate::diagnostic::Trace) -> Result<Vec<u8>, Error> {
    let mut header = [0; HEADER];
    reader.read_exact(&mut header[..1]).await.map_err(|e| { trace.note(crate::diagnostic::io_reason("HEADER",&e)); Error })?;
    trace.note("RESPONSE.START");
    tokio::time::timeout(std::time::Duration::from_secs(10), async {
    reader.read_exact(&mut header[1..]).await.map_err(|e| { trace.note(crate::diagnostic::io_reason("HEADER",&e)); Error })?;
    let total = size(&header).map_err(|_| { trace.note("HEADER.SIZE_LIMIT"); Error })?;
    trace.note("HEADER.OK");
    let mut frame = vec![0; total];
    frame[..HEADER].copy_from_slice(&header);
    reader.read_exact(&mut frame[HEADER..]).await.map_err(|e| { trace.note(crate::diagnostic::io_reason("BODY",&e)); Error })?;
    super::codec::normalize_traced(&frame, |stage| trace.note(stage))
    }).await.map_err(|_| { trace.note("FRAME.TIMEOUT"); Error })?
}
