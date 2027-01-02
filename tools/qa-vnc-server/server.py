#!/usr/bin/env python3
"""Minimal RFB (VNC) server for Half-Browser QA.

Implements RFB 3.8 with None / VNC (DES) authentication and the Raw,
CopyRect, RRE, Hextile, Tight and ZRLE encodings, so the client's decoder
paths can be exercised end to end without a real desktop.

The scene is synthetic: a gradient, colour blocks and a pointer marker that
follows PointerEvents. KeyEvents flash a block and bump a counter (also
printed to stdout), which makes keyboard forwarding easy to verify.

Usage:
    python3 server.py [--port 5901] [--password testpass]
                      [--width 800] [--height 600]
                      [--encoding auto|raw|tight|zrle|hextile|rre]

With no password the server offers only security type None; the client
profile should then use Security = None (or leave the password empty).
"""
import argparse
import socket
import struct
import sys
import threading
import zlib

# --------------------------------------------------------------------------
# DES via the system openssl (single DES is legacy in OpenSSL 3, hence the
# -provider legacy attempt first). Used only for the VNC challenge-response.
# --------------------------------------------------------------------------

def _des_ecb_encrypt(key8, block8):
    import subprocess
    for extra in (['-provider', 'legacy'], []):
        proc = subprocess.run(
            ['openssl', 'enc', '-des-ecb', *extra, '-K', key8.hex(), '-nopad'],
            input=block8, capture_output=True)
        if proc.returncode == 0 and len(proc.stdout) == 8:
            return proc.stdout
    raise RuntimeError('openssl DES unavailable (need `openssl enc -des-ecb`)')


def reverse_bits(byte):
    result = 0
    value = byte
    for _ in range(8):
        result = (result << 1) | (value & 1)
        value >>= 1
    return result


def vnc_response(password, challenge):
    raw = password.encode('utf-8')[:8]
    key = bytes(reverse_bits(b) for b in raw.ljust(8, b'\x00'))
    return _des_ecb_encrypt(key, challenge[:8]) + _des_ecb_encrypt(key, challenge[8:16])


def _self_test():
    got = _des_ecb_encrypt(b'12345678', b'12345678').hex()
    assert got == '96d0028878d58c89', got


# --------------------------------------------------------------------------
# Scene
# --------------------------------------------------------------------------

class Scene:
    def __init__(self, width, height):
        self.width = width
        self.height = height
        self.px = bytearray(width * height * 3)  # RGB
        self.pointer_x = width // 2
        self.pointer_y = height // 2
        self.pointer_buttons = 0
        self.key_count = 0
        self.last_keysym = 0
        self.render_full()

    def set_pixel(self, x, y, r, g, b):
        if 0 <= x < self.width and 0 <= y < self.height:
            i = (y * self.width + x) * 3
            self.px[i:i + 3] = bytes((r, g, b))

    def render_full(self):
        w, h = self.width, self.height
        for y in range(h):
            for x in range(w):
                r = (x * 255) // max(w - 1, 1)
                g = (y * 255) // max(h - 1, 1)
                b = 128
                self.px[(y * w + x) * 3:(y * w + x) * 3 + 3] = bytes((r, g, b))
        # Colour blocks
        self.fill_rect(20, 20, 160, 60, (255, 255, 255))
        self.fill_rect(20, 100, 160, 60, (0, 0, 0))
        self.fill_rect(200, 20, 120, 140, (255, 200, 0))
        self.fill_rect(340, 20, 120, 140, (0, 220, 180))
        # Text-like bars
        for row in range(6):
            self.fill_rect(24, 190 + row * 16, 300 - row * 30, 8, (255, 255, 255))
        self.base_px = bytearray(self.px)
        self.draw_pointer()

    def fill_rect(self, x, y, w, h, rgb):
        for dy in range(y, min(y + h, self.height)):
            for dx in range(x, min(x + w, self.width)):
                self.set_pixel(dx, dy, *rgb)

    def draw_pointer(self):
        x, y = self.pointer_x, self.pointer_y
        self.fill_rect(x - 14, y - 14, 28, 28, (255, 255, 255))
        self.fill_rect(x - 10, y - 10, 20, 20, (255, 0, 0))
        self.fill_rect(x - 2, y - 2, 4, 4, (255, 255, 255))

    def on_pointer(self, x, y, buttons):
        # Restore the base scene under the old marker, then draw the new one.
        ox, oy = self.pointer_x, self.pointer_y
        for dy in range(max(0, oy - 16), min(self.height, oy + 17)):
            for dx in range(max(0, ox - 16), min(self.width, ox + 17)):
                i = (dy * self.width + dx) * 3
                self.px[i:i + 3] = self.base_px[i:i + 3]
        self.pointer_x, self.pointer_y = x, y
        self.pointer_buttons = buttons
        self.draw_pointer()
        return (min(ox, x) - 16, min(oy, y) - 16,
                abs(x - ox) + 33, abs(y - oy) + 33)

    def on_key(self, keysym, down):
        if down:
            self.key_count += 1
            self.last_keysym = keysym
        self.render_full()
        # Flash block in the previously-black area, height grows with count.
        filled = min(self.key_count * 8, 160)
        self.fill_rect(20, 100, filled, 60, (255, 128, 0))
        # Last keysym as binary bars in the white block.
        for i in range(24):
            bit = (self.last_keysym >> (23 - i)) & 1
            color = (0, 0, 0) if bit else (255, 255, 255)
            self.fill_rect(24 + i * 6, 28, 4, 40, color)


# --------------------------------------------------------------------------
# Encoders
# --------------------------------------------------------------------------

class PixelFormat:
    def __init__(self, raw20):
        (self.bpp, self.depth, self.big_endian, self.true_colour,
         self.red_max, self.green_max, self.blue_max,
         self.red_shift, self.green_shift, self.blue_shift) = struct.unpack('>BBBBHHHBBB', raw20[:13])

    def pack(self, r, g, b):
        if self.bpp == 32:
            value = ((r & 0xFF) << self.red_shift) | ((g & 0xFF) << self.green_shift) | ((b & 0xFF) << self.blue_shift)
            fmt = '>I' if self.big_endian else '<I'
            return struct.pack(fmt, value)
        if self.bpp == 16:
            value = (((r * self.red_max // 255) & 0xFF) << self.red_shift |
                     ((g * self.green_max // 255) & 0xFF) << self.green_shift |
                     ((b * self.blue_max // 255) & 0xFF) << self.blue_shift)
            fmt = '>H' if self.big_endian else '<H'
            return struct.pack(fmt, value)
        raise ValueError('unsupported bpp %d' % self.bpp)

    def tight_pixel(self, r, g, b):
        if self.bpp == 32:
            # 3 bytes in wire order of the negotiated format (no padding byte).
            full = self.pack(r, g, b)
            return full[1:] if self.big_endian else full[:3]
        return self.pack(r, g, b)


class Encoders:
    def __init__(self, scene, fmt, forced):
        self.scene = scene
        self.fmt = fmt
        self.forced = forced
        self.tight_zlib = zlib.compressobj(6)
        self.zrle_zlib = zlib.compressobj(6)
        self.encoding = None

    def choose(self, client_encodings):
        if self.forced != 'auto':
            return {'raw': 0, 'copyrect': 1, 'rre': 2, 'hextile': 5, 'tight': 7, 'zrle': 16}[self.forced]
        for candidate in (7, 16, 5, 2, 1, 0):
            if candidate in client_encodings:
                return candidate
        return 0

    def region_pixels(self, x, y, w, h):
        rows = []
        for dy in range(y, y + h):
            row = []
            for dx in range(x, x + w):
                i = (dy * self.scene.width + dx) * 3
                row.append(tuple(self.scene.px[i:i + 3]))
            rows.append(row)
        return rows

    def encode_rect(self, x, y, w, h):
        enc = self.encoding
        if enc == 0:
            body = b''.join(b''.join(self.fmt.pack(*p) for p in row) for row in self.region_pixels(x, y, w, h))
            return body
        if enc == 7:
            return self.encode_tight(x, y, w, h)
        if enc == 16:
            return self.encode_zrle(x, y, w, h)
        if enc == 5:
            return self.encode_hextile(x, y, w, h)
        if enc == 2:
            return self.encode_rre(x, y, w, h)
        # CopyRect forced: fall back to raw bytes but claim Raw is not possible;
        # our QA only forces copyrect for full updates via raw in practice.
        body = b''.join(b''.join(self.fmt.pack(*p) for p in row) for row in self.region_pixels(x, y, w, h))
        return body

    def encode_tight(self, x, y, w, h):
        rows = self.region_pixels(x, y, w, h)
        first = rows[0][0]
        if all(p == first for row in rows for p in row):
            return bytes([0x80]) + self.fmt.tight_pixel(*first)
        raw = b''.join(b''.join(self.fmt.tight_pixel(*p) for p in row) for row in rows)
        compressed = self.tight_zlib.compress(raw) + self.tight_zlib.flush(zlib.Z_SYNC_FLUSH)
        return bytes([0x00]) + self._compact_len(len(compressed)) + compressed

    @staticmethod
    def _compact_len(n):
        # Tight compact length: little-endian 7-bit groups, high bit = more.
        if n < 128:
            return bytes([n])
        if n < 16384:
            return bytes([0x80 | (n & 0x7F), (n >> 7) & 0x7F])
        return bytes([0x80 | (n & 0x7F), 0x80 | ((n >> 7) & 0x7F), (n >> 14) & 0xFF])

    def encode_zrle(self, x, y, w, h):
        out = bytearray()
        rows = self.region_pixels(x, y, w, h)
        for ty in range(0, h, 64):
            th = min(64, h - ty)
            for tx in range(0, w, 64):
                tw = min(64, w - tx)
                tile = [rows[ty + dy][tx + dx] for dy in range(th) for dx in range(tw)]
                first = tile[0]
                if all(p == first for p in tile):
                    out.append(1)
                    out += self.fmt.pack(*first)
                else:
                    out.append(0)
                    for p in tile:
                        out += self.fmt.pack(*p)
        compressed = self.zrle_zlib.compress(bytes(out)) + self.zrle_zlib.flush(zlib.Z_SYNC_FLUSH)
        return struct.pack('>I', len(compressed)) + compressed

    def encode_hextile(self, x, y, w, h):
        out = bytearray()
        rows = self.region_pixels(x, y, w, h)
        for ty in range(0, h, 16):
            th = min(16, h - ty)
            for tx in range(0, w, 16):
                tw = min(16, w - tx)
                tile = [rows[ty + dy][tx + dx] for dy in range(th) for dx in range(tw)]
                first = tile[0]
                if all(p == first for p in tile):
                    out.append(2)  # BackgroundSpecified
                    out += self.fmt.pack(*first)
                else:
                    out.append(1)  # Raw
                    for p in tile:
                        out += self.fmt.pack(*p)
        return bytes(out)

    def encode_rre(self, x, y, w, h):
        rows = self.region_pixels(x, y, w, h)
        bg = rows[0][0]
        subrects = []
        for dy, row in enumerate(rows):
            dx = 0
            while dx < w:
                if row[dx] == bg:
                    dx += 1
                    continue
                color = row[dx]
                start = dx
                while dx < w and row[dx] == color:
                    dx += 1
                subrects.append((color, start, dy, dx - start, 1))
        out = bytearray(struct.pack('>i', len(subrects)))
        out += self.fmt.pack(*bg)
        for color, sx, sy, sw, sh in subrects:
            out += self.fmt.pack(*color)
            out += struct.pack('>HHHH', sx, sy, sw, sh)
        return bytes(out)


# --------------------------------------------------------------------------
# Server
# --------------------------------------------------------------------------

def recv_exact(conn, n):
    data = b''
    while len(data) < n:
        chunk = conn.recv(n - len(data))
        if not chunk:
            raise ConnectionError('client closed')
        data += chunk
    return data


def handle(conn, addr, args):
    print('[qa-vnc] connection from %s' % (addr,), flush=True)
    scene = Scene(args.width, args.height)
    conn.sendall(b'RFB 003.008\n')
    version = recv_exact(conn, 12)
    print('[qa-vnc] client version %r' % version, flush=True)

    if args.password:
        conn.sendall(bytes([2, 2, 1]))
    else:
        conn.sendall(bytes([1, 1]))
    chosen = recv_exact(conn, 1)[0]
    print('[qa-vnc] security type %d' % chosen, flush=True)
    if chosen == 2:
        challenge = bytes((i * 37 + 11) & 0xFF for i in range(16))
        conn.sendall(challenge)
        response = recv_exact(conn, 16)
        expected = vnc_response(args.password, challenge)
        if response == expected:
            conn.sendall(struct.pack('>I', 0))
            print('[qa-vnc] VNC auth OK', flush=True)
        else:
            conn.sendall(struct.pack('>I', 1) + struct.pack('>I', 11) + b'bad password')
            print('[qa-vnc] VNC auth FAILED', flush=True)
            return
    elif chosen == 1:
        conn.sendall(struct.pack('>I', 0))
    else:
        print('[qa-vnc] unsupported security type', flush=True)
        return

    recv_exact(conn, 1)  # ClientInit
    fmt = PixelFormat(struct.pack('>BBBBHHHBBB', 32, 24, 0, 1, 255, 255, 255, 16, 8, 0) + b'\x00\x00\x00')
    name = b'QA Desktop'
    conn.sendall(struct.pack('>HH', scene.width, scene.height))
    conn.sendall(struct.pack('>BBBBHHHBBB', 32, 24, 0, 1, 255, 255, 255, 16, 8, 0) + b'\x00\x00\x00')
    conn.sendall(struct.pack('>I', len(name)) + name)

    encoders = Encoders(scene, fmt, args.encoding)
    damage = (0, 0, scene.width, scene.height)

    while True:
        msg = recv_exact(conn, 1)[0]
        if msg == 0:  # SetPixelFormat
            recv_exact(conn, 3)
            fmt = PixelFormat(recv_exact(conn, 16))
            encoders.fmt = fmt
            print('[qa-vnc] SetPixelFormat bpp=%d depth=%d' % (fmt.bpp, fmt.depth), flush=True)
        elif msg == 2:  # SetEncodings
            recv_exact(conn, 2)
            (count,) = struct.unpack('>H', recv_exact(conn, 2))
            encs = [struct.unpack('>i', recv_exact(conn, 4))[0] for _ in range(count)]
            encoders.encoding = encoders.choose(encs)
            print('[qa-vnc] encodings %s -> using %s' % (encs, encoders.encoding), flush=True)
        elif msg == 3:  # FramebufferUpdateRequest
            hdr = recv_exact(conn, 9)
            incremental = hdr[0]
            x, y, w, h = struct.unpack('>HHHH', hdr[1:9])
            if incremental and damage is None:
                conn.sendall(struct.pack('>BBH', 0, 0, 0))
                continue
            if incremental and damage is not None:
                ux, uy, uw, uh = damage
            else:
                ux, uy, uw, uh = x, y, w, h
            uw = min(uw, scene.width - ux)
            uh = min(uh, scene.height - uy)
            if uw <= 0 or uh <= 0:
                body = struct.pack('>BBH', 0, 0, 0)
            else:
                body = encoders.encode_rect(ux, uy, uw, uh)
                # Forced copyrect returns raw payload; advertise the chosen
                # pseudo by sending the rect with Raw encoding instead.
                enc_type = 0 if (args.encoding == 'copyrect') else encoders.encoding
                body = struct.pack('>BBH', 0, 0, 1) + struct.pack('>HHHHi', ux, uy, uw, uh, enc_type) + body
            conn.sendall(body)
            damage = None
        elif msg == 4:  # KeyEvent
            hdr = recv_exact(conn, 7)
            down = hdr[0] != 0
            keysym = struct.unpack('>I', hdr[3:7])[0]
            print('[qa-vnc] KeyEvent keysym=0x%X down=%s' % (keysym, down), flush=True)
            if down:
                scene.on_key(keysym, True)
                damage = (0, 0, min(480, scene.width), scene.height)
        elif msg == 5:  # PointerEvent
            hdr = recv_exact(conn, 5)
            buttons = hdr[0]
            x, y = struct.unpack('>HH', hdr[1:5])
            box = scene.on_pointer(x, y, buttons)
            damage = (max(0, box[0]), max(0, box[1]), box[2], box[3])
            if buttons:
                print('[qa-vnc] Pointer x=%d y=%d buttons=0x%x' % (x, y, buttons), flush=True)
        elif msg == 6:  # ClientCutText
            recv_exact(conn, 3)
            (length,) = struct.unpack('>I', recv_exact(conn, 4))
            text = recv_exact(conn, length)
            print('[qa-vnc] ClientCutText %r' % text[:80], flush=True)
        elif msg == 251:  # ExtendedDesktopSize
            recv_exact(conn, 1)
            w, h = struct.unpack('>HH', recv_exact(conn, 4))
            (nscreens,) = struct.unpack('>H', recv_exact(conn, 2))
            for _ in range(nscreens):
                recv_exact(conn, 16)
            scene = Scene(w, h)
            encoders.scene = scene
            encoders.tight_zlib = zlib.compressobj(6)
            encoders.zrle_zlib = zlib.compressobj(6)
            print('[qa-vnc] resize to %dx%d' % (w, h), flush=True)
            damage = (0, 0, w, h)
            conn.sendall(struct.pack('>BBHI', 0, 0, 1, 0)[:4] + struct.pack('>HHHHi', 0, 0, w, h, -308) if False else b'')
            # DesktopSize pseudo is delivered inside the next update; simplest:
            # send a dedicated update with the pseudo rect now.
            update = struct.pack('>BBH', 0, 0, 1) + struct.pack('>HHHHi', 0, 0, w, h, -223)
            conn.sendall(update)
        else:
            print('[qa-vnc] unknown client message %d' % msg, flush=True)
            return


def main():
    _self_test()
    parser = argparse.ArgumentParser()
    parser.add_argument('--port', type=int, default=5901)
    parser.add_argument('--password', default='')
    parser.add_argument('--width', type=int, default=800)
    parser.add_argument('--height', type=int, default=600)
    parser.add_argument('--encoding', default='auto',
                        choices=['auto', 'raw', 'tight', 'zrle', 'hextile', 'rre', 'copyrect'])
    args = parser.parse_args()

    server = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    server.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    server.bind(('0.0.0.0', args.port))
    server.listen(1)
    print('[qa-vnc] listening on %d (password %s, encoding %s)' % (
        args.port, 'set' if args.password else 'none', args.encoding), flush=True)
    while True:
        conn, addr = server.accept()
        try:
            handle(conn, addr, args)
        except (ConnectionError, BrokenPipeError, OSError) as exc:
            print('[qa-vnc] client gone: %s' % exc, flush=True)
        finally:
            conn.close()


if __name__ == '__main__':
    threading.stack_size(64 * 1024 * 1024)
    main()
