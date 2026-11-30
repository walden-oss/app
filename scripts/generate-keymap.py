"""Compile the standard evdev US keymap for use by Wayland clients."""
import ctypes as c
import sys

lib = c.CDLL("libxkbcommon.so.0")


def bind(name, result, *arguments):
    api = getattr(lib, name)
    api.restype = result
    api.argtypes = arguments
    return api


class Rules(c.Structure):
    _fields_ = [(key, c.c_char_p) for key in ("rules", "model", "layout", "variant", "options")]


context = bind("xkb_context_new", c.c_void_p, c.c_int)(0)
if not context:
    sys.exit("Unable to create an XKB context")
rules = Rules(b"evdev", b"pc105", b"us", None, None)
keymap = bind("xkb_keymap_new_from_names", c.c_void_p, c.c_void_p, c.POINTER(Rules), c.c_int)(
    context, c.byref(rules), 0
)
if not keymap:
    sys.exit("Unable to compile an XKB keymap")
serialized = bind("xkb_keymap_get_as_string", c.c_char_p, c.c_void_p, c.c_int)(keymap, 1)
if not serialized:
    sys.exit("Unable to serialize an XKB keymap")
sys.stdout.buffer.write(serialized)
