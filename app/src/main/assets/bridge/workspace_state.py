"""One bounded, immutable MessagePack state record per Unix seqpacket connection."""
import json
from pathlib import Path
import socket
import sys

BRIDGE = Path(__file__).resolve().parent
sys.path.insert(0, str(BRIDGE / "msgpack.zip"))
import msgpack

PACKET_LIMIT = 65536


def read_state(path=BRIDGE / "state"):
    with socket.socket(socket.AF_UNIX, socket.SOCK_SEQPACKET) as sock:
        sock.settimeout(2)
        sock.connect(str(path))
        raw, _, flags, _ = sock.recvmsg(PACKET_LIMIT)
    if not raw or flags & socket.MSG_TRUNC:
        raise ValueError("Incomplete Android state packet")
    snapshot = msgpack.unpackb(raw, raw=False, max_map_len=1024, max_array_len=1024,
                               max_str_len=2048, max_bin_len=2048)
    if not isinstance(snapshot, dict) or snapshot.get("schema") != 1:
        raise ValueError("Unknown Android state schema")
    return snapshot


if __name__ == "__main__":
    print(json.dumps(read_state(), ensure_ascii=False, indent=2))
