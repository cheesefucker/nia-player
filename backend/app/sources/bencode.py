import hashlib


class BencodeError(ValueError):
    pass


def _decode(data: bytes, index: int):
    if index >= len(data):
        raise BencodeError("unexpected end of data")
    marker = data[index:index + 1]
    if marker == b"i":
        end = data.index(b"e", index)
        return int(data[index + 1:end]), end + 1
    if marker == b"l":
        index += 1
        items = []
        while data[index:index + 1] != b"e":
            item, index = _decode(data, index)
            items.append(item)
        return items, index + 1
    if marker == b"d":
        index += 1
        result = {}
        while data[index:index + 1] != b"e":
            key, index = _decode(data, index)
            item, index = _decode(data, index)
            result[key] = item
        return result, index + 1
    if marker.isdigit():
        colon = data.index(b":", index)
        length = int(data[index:colon])
        start = colon + 1
        return data[start:start + length], start + length
    raise BencodeError(f"invalid marker {marker!r} at {index}")


def decode(data: bytes):
    try:
        result, end = _decode(data, 0)
    except (ValueError, IndexError) as exc:
        raise BencodeError(str(exc)) from exc
    return result


def encode(item) -> bytes:
    if isinstance(item, int):
        return b"i%de" % item
    if isinstance(item, str):
        item = item.encode()
    if isinstance(item, bytes):
        return b"%d:%s" % (len(item), item)
    if isinstance(item, list):
        return b"l" + b"".join(encode(i) for i in item) + b"e"
    if isinstance(item, dict):
        parts = []
        for key in sorted(item):
            raw_key = key.encode() if isinstance(key, str) else key
            parts.append(encode(raw_key) + encode(item[key]))
        return b"d" + b"".join(parts) + b"e"
    raise TypeError(f"cannot bencode {type(item)}")


def torrent_info(data: bytes) -> tuple[str, str]:
    torrent = decode(data)
    if not isinstance(torrent, dict) or b"info" not in torrent:
        raise BencodeError("not a torrent file")
    info = torrent[b"info"]
    info_hash = hashlib.sha1(encode(info)).hexdigest()
    raw_name = info.get(b"name.utf-8") or info.get(b"name") or b"torrent"
    return info_hash, raw_name.decode("utf-8", errors="replace")
