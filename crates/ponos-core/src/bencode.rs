use sha1::{Digest, Sha1};

fn skip(data: &[u8], index: usize) -> anyhow::Result<usize> {
    let marker = *data.get(index).ok_or_else(|| anyhow::anyhow!("unexpected end of data"))?;
    match marker {
        b'i' => {
            let end = data[index..].iter().position(|byte| *byte == b'e').ok_or_else(|| anyhow::anyhow!("unterminated integer"))?;
            Ok(index + end + 1)
        }
        b'l' | b'd' => {
            let mut position = index + 1;
            while data.get(position) != Some(&b'e') {
                position = skip(data, position)?;
            }
            Ok(position + 1)
        }
        b'0'..=b'9' => {
            let colon = data[index..].iter().position(|byte| *byte == b':').ok_or_else(|| anyhow::anyhow!("invalid string"))? + index;
            let length: usize = std::str::from_utf8(&data[index..colon])?.parse()?;
            let end = colon + 1 + length;
            if end > data.len() {
                anyhow::bail!("unexpected end of data");
            }
            Ok(end)
        }
        other => anyhow::bail!("invalid marker {:?} at {index}", other as char),
    }
}

fn read_string(data: &[u8], index: usize) -> anyhow::Result<(&[u8], usize)> {
    let colon = data[index..].iter().position(|byte| *byte == b':').ok_or_else(|| anyhow::anyhow!("invalid string"))? + index;
    let length: usize = std::str::from_utf8(&data[index..colon])?.parse()?;
    let end = colon + 1 + length;
    let slice = data.get(colon + 1..end).ok_or_else(|| anyhow::anyhow!("unexpected end of data"))?;
    Ok((slice, end))
}

fn dict_entries(data: &[u8], index: usize) -> anyhow::Result<Vec<(Vec<u8>, usize, usize)>> {
    if data.get(index) != Some(&b'd') {
        anyhow::bail!("not a dictionary");
    }
    let mut entries = Vec::new();
    let mut position = index + 1;
    while data.get(position) != Some(&b'e') {
        let (key, value_start) = read_string(data, position)?;
        let value_end = skip(data, value_start)?;
        entries.push((key.to_vec(), value_start, value_end));
        position = value_end;
    }
    Ok(entries)
}

pub fn torrent_info(data: &[u8]) -> anyhow::Result<(String, String)> {
    let root = dict_entries(data, 0)?;
    let (_, info_start, info_end) = root.iter().find(|(key, _, _)| key == b"info").cloned().ok_or_else(|| anyhow::anyhow!("not a torrent file"))?;
    let info_hash = hex::encode(Sha1::digest(&data[info_start..info_end]));
    let info = dict_entries(data, info_start)?;
    let mut name = b"torrent".to_vec();
    for wanted in [&b"name.utf-8"[..], &b"name"[..]] {
        if let Some((_, start, _)) = info.iter().find(|(key, _, _)| key.as_slice() == wanted) {
            name = read_string(data, *start)?.0.to_vec();
            break;
        }
    }
    Ok((info_hash, String::from_utf8_lossy(&name).into_owned()))
}
