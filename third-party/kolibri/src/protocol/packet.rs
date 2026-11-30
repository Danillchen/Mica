use super::Error;

fn take<'a>(src: &mut &'a [u8], n: usize) -> Result<&'a [u8], Error> {
    if n > src.len() { return Err(Error); }
    let (item, tail) = src.split_at(n);
    *src = tail;
    Ok(item)
}

fn number(src: &mut &[u8], width: usize) -> Result<usize, Error> {
    take(src, width)?.iter().try_fold(0usize, |v, b| v.checked_mul(256)?.checked_add(*b as usize)).ok_or(Error)
}

fn value(src: &mut &[u8], depth: usize, budget: &mut usize, max_collection: usize) -> Result<(), Error> {
    if depth > 16 || *budget == 0 { return Err(Error); }
    *budget -= 1;
    let tag = number(src, 1)?;
    let (count, map) = match tag {
        0x80..=0x8f => (tag & 15, true),
        0x90..=0x9f => (tag & 15, false),
        0xdc..=0xdf => (number(src, if tag & 1 == 0 {2} else {4})?, tag >= 0xde),
        0xa0..=0xbf | 0xd9..=0xdb => {
            let n = if tag < 0xc0 { tag & 31 } else { number(src, 1 << (tag - 0xd9))? };
            if n > 16384 { return Err(Error); }
            std::str::from_utf8(take(src,n)?).map_err(|_| Error)?;
            return Ok(());
        }
        0xc4..=0xc6 => {
            let n = number(src, 1 << (tag - 0xc4))?;
            if n > 32768 { return Err(Error); }
            take(src,n)?; return Ok(());
        }
        _ => {
            let width = match tag {
                0..=0x7f | 0xc0 | 0xc2 | 0xc3 | 0xe0..=0xff => 0,
                0xcc | 0xd0 => 1, 0xcd | 0xd1 => 2, 0xce | 0xd2 | 0xca => 4,
                0xcf | 0xd3 | 0xcb => 8, _ => return Err(Error),
            };
            take(src,width)?; return Ok(());
        }
    };
    if count > max_collection { return Err(Error); }
    for _ in 0..count {
        if map { value(src, depth + 1, budget, max_collection)?; }
        value(src, depth + 1, budget, max_collection)?;
    }
    Ok(())
}

pub fn validate_incoming(mut src: &[u8]) -> Result<(), Error> {
    value(&mut src, 0, &mut 262144, 16384)?;
    if src.is_empty() { Ok(()) } else { Err(Error) }
}

pub fn validate(mut src: &[u8]) -> Result<(), Error> {
    value(&mut src, 0, &mut 4096, 256)?;
    if src.is_empty() { Ok(()) } else { Err(Error) }
}

