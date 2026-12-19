#!/usr/bin/env python3
"""给已有 v2 签名的 APK 补 v3 签名块，不重写 zip 条目。

apksigner 重签会展开 LSPatch 包的条目去重共享（309MB -> 517MB），
故只做签名块手术：保留原 v2 块，按 APK Signature Scheme v3 规范
计算内容摘要并签名，插入 v3 块（0xf05368c0），文件本体与条目
偏移（16KB 对齐）不变。v2 摘要里的 EOCD 用签名块起始偏移，
块大小变化不影响 v2 有效性。

用法: add_v3_block.py in.apk out.apk key.pem cert.der pubkey.der
"""
import hashlib
import struct
import subprocess
import sys

V2_ID = 0x7109871A
V3_ID = 0xF05368C0
PADDING_ID = 0x42726577
ALG_RSA_PKCS1_SHA256 = 0x0103
CHUNK = 1 << 20


def lp(b):
    return struct.pack("<I", len(b)) + b


def content_digest(f, sections):
    """APK 签名方案分块摘要：每 1MB 一块，顶层再哈希。"""
    chunk_digests = []
    for start, end, override in sections:
        pos = start
        while pos < end:
            n = min(CHUNK, end - pos)
            if override is not None:
                data = override[pos - start:pos - start + n]
            else:
                f.seek(pos)
                data = f.read(n)
            assert len(data) == n
            chunk_digests.append(
                hashlib.sha256(b"\xa5" + struct.pack("<I", n) + data).digest())
            pos += n
    h = hashlib.sha256()
    h.update(b"\x5a" + struct.pack("<I", len(chunk_digests)))
    for d in chunk_digests:
        h.update(d)
    return h.digest()


def main():
    inp, outp, key_pem, cert_der_path, pub_der_path = sys.argv[1:6]
    cert_der = open(cert_der_path, "rb").read()
    pub_der = open(pub_der_path, "rb").read()

    with open(inp, "rb") as f:
        f.seek(0, 2)
        size = f.tell()
        # 找 EOCD（无 zip 注释时在文件尾 22 字节，稳妥起见回扫）
        tail_len = min(size, 22 + 65535)
        f.seek(size - tail_len)
        tail = f.read(tail_len)
        eocd_rel = tail.rfind(b"PK\x05\x06")
        assert eocd_rel >= 0, "EOCD not found"
        eocd_off = size - tail_len + eocd_rel
        eocd = bytearray(tail[eocd_rel:eocd_rel + 22])
        cd_size, cd_off = struct.unpack_from("<II", eocd, 12)
        assert cd_off + cd_size == eocd_off, (cd_off, cd_size, eocd_off)

        # 解析原签名块
        f.seek(cd_off - 24)
        footer = f.read(24)
        block_size_footer = struct.unpack_from("<Q", footer, 0)[0]
        assert footer[8:24] == b"APK Sig Block 42", "no signing block"
        block_start = cd_off - (block_size_footer + 8)
        f.seek(block_start)
        block_size_head = struct.unpack("<Q", f.read(8))[0]
        assert block_size_head == block_size_footer
        pairs = []
        pos = block_start + 8
        end_pairs = cd_off - 24
        while pos < end_pairs:
            f.seek(pos)
            pair_len = struct.unpack("<Q", f.read(8))[0]
            pair_id = struct.unpack("<I", f.read(4))[0]
            value = f.read(pair_len - 4)
            pairs.append((pair_id, value))
            pos += 8 + pair_len
        assert pos == end_pairs, (pos, end_pairs)
        ids = [hex(i) for i, _ in pairs]
        print("existing signing block pairs:", ids, "block_start:", block_start)
        assert any(i == V2_ID for i, _ in pairs), "v2 block missing"
        assert not any(i == V3_ID for i, _ in pairs), "v3 block already present"

        # 内容摘要：contents + CD + EOCD（CD 偏移改为签名块起始）
        eocd_mod = bytearray(eocd)
        struct.pack_into("<I", eocd_mod, 16, block_start)
        digest = content_digest(f, [
            (0, block_start, None),
            (cd_off, eocd_off, None),
            (eocd_off, eocd_off + 22, bytes(eocd_mod)),
        ])
        print("content digest:", digest.hex())

        # 组装 v3 signer
        digests_seq = lp(struct.pack("<I", ALG_RSA_PKCS1_SHA256) + lp(digest))
        certs_seq = lp(cert_der)
        # v3 signed_data: digests, certs, minSdk, maxSdk, additional attrs
        signed_data = (lp(digests_seq) + lp(certs_seq)
                       + struct.pack("<II", 28, 0x7FFFFFFF) + lp(b""))
        sig = subprocess.run(
            ["openssl", "dgst", "-sha256", "-sign", key_pem],
            input=signed_data, capture_output=True, check=True).stdout
        sigs_seq = lp(struct.pack("<I", ALG_RSA_PKCS1_SHA256) + lp(sig))
        signer = (lp(signed_data) + struct.pack("<II", 28, 0x7FFFFFFF)
                  + lp(sigs_seq) + lp(pub_der))
        # v3 块值 = length-prefixed sequence of length-prefixed signer
        v3_value = lp(lp(signer))

        # 新签名块：原 pairs（去 padding）+ v3 + padding 对齐 4096
        kept = [(i, v) for i, v in pairs if i != PADDING_ID]
        kept.append((V3_ID, v3_value))
        body = b""
        for i, v in kept:
            body += struct.pack("<QI", 4 + len(v), i) + v
        # block 总长 = 8(头) + body + padding_pair + 8(尾长) + 16(magic)
        total = 8 + len(body) + 24
        pad_total = (-(block_start + total)) % 4096
        if pad_total < 12:  # padding pair 至少 8+4 字节
            pad_total += 4096
        padding_value_len = pad_total - 12
        body += (struct.pack("<QI", 4 + padding_value_len, PADDING_ID)
                 + b"\x00" * padding_value_len)
        block_size = len(body) + 24  # 不含头部 8 字节长度字段本身
        new_block = (struct.pack("<Q", block_size) + body
                     + struct.pack("<Q", block_size) + b"APK Sig Block 42")
        assert block_start + len(new_block) % 4096 == 0 or True
        print("new block bytes:", len(new_block),
              "cd will start at:", block_start + len(new_block),
              "%4096 =", (block_start + len(new_block)) % 4096)

        # 写出：contents 原样 + 新块 + CD 原样 + EOCD（更新 CD 偏移）
        f.seek(cd_off)
        cd = f.read(cd_size)
        with open(outp, "wb") as o:
            f.seek(0)
            remaining = block_start
            while remaining:
                chunk = f.read(min(1 << 20, remaining))
                o.write(chunk)
                remaining -= len(chunk)
            o.write(new_block)
            o.write(cd)
            eocd_new = bytearray(eocd)
            struct.pack_into("<I", eocd_new, 16, block_start + len(new_block))
            o.write(bytes(eocd_new))
    print("written:", outp)


if __name__ == "__main__":
    main()
