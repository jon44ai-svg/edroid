#!/usr/bin/env python3
"""Minimal zipalign replacement (Termux has no zipalign package).

Supports the CLI subset AGP uses:
  zipalign [-f] [-v] [-z] [-p] [-P pagesize_kb] <align> <in> <out>
  zipalign -c [-v] [-p] [-P pagesize_kb] <align> <in>
Stored (uncompressed) entries are padded via the local-header extra field
so their data starts on <align> boundaries; .so entries use the page size
(-P, default 4 KB with -p). Compressed data is copied raw, entry order and
metadata are preserved. Alignment happens before signing in AGP, so no
signature block needs preserving.
"""
import struct, sys, zipfile

def parse_args(argv):
    force = verbose = check = recompress = page = False
    pagesize = 4096
    pos = []
    i = 0
    while i < len(argv):
        a = argv[i]
        if a == "-P":
            i += 1; pagesize = int(argv[i]) * 1024; page = True
        elif a.startswith("-P"):
            pagesize = int(a[2:]) * 1024; page = True
        elif a.startswith("-") and a != "-":
            for ch in a[1:]:
                if ch == "f": force = True
                elif ch == "v": verbose = True
                elif ch == "c": check = True
                elif ch == "z": recompress = True
                elif ch == "p": page = True
                else: raise SystemExit(f"zipalign.py: unknown option -{ch}")
        else:
            pos.append(a)
        i += 1
    return force, verbose, check, recompress, page, pagesize, pos

def entry_align(info, align, page, pagesize):
    if info.compress_type != zipfile.ZIP_STORED:
        return 1
    if page and info.filename.endswith(".so"):
        return pagesize
    return align

def data_offset(raw, info):
    # local header: 30 bytes + name + extra
    nlen, elen = struct.unpack_from("<HH", raw, info.header_offset + 26)
    return info.header_offset + 30 + nlen + elen

def main(argv):
    force, verbose, check, recompress, page, pagesize, pos = parse_args(argv)
    if check:
        align, infile = int(pos[0]), pos[1]
        raw = open(infile, "rb").read()
        ok = True
        with zipfile.ZipFile(infile) as z:
            for info in z.infolist():
                a = entry_align(info, align, page, pagesize)
                if a > 1:
                    off = data_offset(raw, info)
                    good = off % a == 0
                    ok = ok and good
                    if verbose:
                        print(f"{off} {info.filename} {'(OK)' if good else '(BAD - ' + str(off % a) + ')'}")
        if verbose:
            print("Verification successful" if ok else "Verification FAILED")
        return 0 if ok else 1

    align, infile, outfile = int(pos[0]), pos[1], pos[2]
    raw = open(infile, "rb").read()
    out = bytearray()
    central = []
    with zipfile.ZipFile(infile) as z:
        infos = z.infolist()
        for info in infos:
            name = info.filename.encode("utf-8")
            # raw compressed data from the source file
            src_off = data_offset(raw, info)
            comp = raw[src_off:src_off + info.compress_size]
            method = info.compress_type
            crc, usize = info.CRC, info.file_size
            if recompress and method == zipfile.ZIP_DEFLATED:
                import zlib
                data = z.read(info.filename)
                co = zlib.compressobj(9, zlib.DEFLATED, -15)
                comp = co.compress(data) + co.flush()
            a = entry_align(info, align, page, pagesize)
            header_offset = len(out)
            # extra field: keep original central extra out of local header;
            # use a padding extra (ID 0xd935, like real zipalign) if needed
            base = header_offset + 30 + len(name)
            pad = 0
            if a > 1 and base % a != 0:
                pad = a - (base % a)
                if pad < 4:  # extra field needs 4-byte header
                    pad += a
            extra = b""
            if pad:
                extra = struct.pack("<HH", 0xD935, pad - 4) + b"\x00" * (pad - 4)
            flags = info.flag_bits & ~0x08  # sizes are in header, no data descriptor
            if any(ord(c) > 127 for c in info.filename):
                flags |= 0x800
            dostime = info.date_time
            dos_time = (dostime[3] << 11) | (dostime[4] << 5) | (dostime[5] // 2)
            dos_date = ((dostime[0] - 1980) << 9) | (dostime[1] << 5) | dostime[2]
            out += struct.pack("<IHHHHHIIIHH", 0x04034B50, 20, flags, method,
                               dos_time, dos_date, crc, len(comp), usize,
                               len(name), len(extra))
            out += name + extra + comp
            central.append((info, name, flags, method, dos_time, dos_date,
                            crc, len(comp), usize, header_offset))
            if verbose:
                print(f"{header_offset + 30 + len(name) + len(extra)} {info.filename}")
    cd_start = len(out)
    for info, name, flags, method, dos_time, dos_date, crc, csize, usize, hoff in central:
        out += struct.pack("<IHHHHHHIIIHHHHHII", 0x02014B50,
                           (3 << 8) | 20, 20, flags, method, dos_time, dos_date,
                           crc, csize, usize, len(name), 0, 0, 0, 0,
                           info.external_attr, hoff)
        out += name
    out += struct.pack("<IHHHHIIH", 0x06054B50, 0, 0, len(central),
                       len(central), len(out) - cd_start, cd_start, 0)
    with open(outfile, "wb") as f:
        f.write(out)
    return 0

if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
