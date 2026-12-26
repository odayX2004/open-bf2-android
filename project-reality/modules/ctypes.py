# Stand-in for ctypes: the few value types Project Reality's scripts use for arithmetic. There is no memory access.
class _Value(object):
    def __init__(self, value=0):
        self.value = value


def _integer(bits, signed):
    class Integer(_Value):
        def __init__(self, value=0):
            value = int(value) & (1 << bits) - 1
            if signed and value >> bits - 1:
                value -= 1 << bits
            self.value = value
    return Integer


c_int8 = c_byte = _integer(8, True)
c_uint8 = c_ubyte = _integer(8, False)
c_int16 = c_short = _integer(16, True)
c_uint16 = c_ushort = _integer(16, False)
c_int32 = c_int = c_long = _integer(32, True)
c_uint32 = c_uint = c_ulong = _integer(32, False)
c_int64 = c_longlong = _integer(64, True)
c_uint64 = c_ulonglong = _integer(64, False)
c_void_p = c_size_t = c_uint64


class c_float(_Value):
    def __init__(self, value=0.0):
        import struct
        self.value = struct.unpack('<f', struct.pack('<f', value))[0]


class c_double(_Value):
    pass


def _unavailable(*args, **kwargs):
    raise NotImplementedError('memory access is not available in this engine')


POINTER = addressof = cast = string_at = create_string_buffer = create_unicode_buffer = pointer = byref = _unavailable
sizeof = _unavailable


class Structure(object):
    pass


Union = Structure
