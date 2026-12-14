# Encrypted file format (`.senc`, version 1)

Strata Files encrypts single files with a password (selection menu › Encrypt…). The code is
`core/crypto/src/main/kotlin/dev/strata/files/crypto/FileCrypto.kt`; `FileCryptoTest.matchesDocumentedFormat`
decrypts a file by hand from this description, so this document and the code cannot drift apart.

## Layout

All integers are big-endian.

| Offset | Size | Field |
|-------:|-----:|-------|
| 0 | 4 | Magic `SFEN` (ASCII) |
| 4 | 1 | Format version, `1` |
| 5 | 1 | Key derivation: `1` = PBKDF2-HMAC-SHA256, 256-bit key |
| 6 | 4 | PBKDF2 iterations (written as 600,000; readers accept 10,000 – 10,000,000) |
| 10 | 16 | Salt, random per file |
| 26 | 4 | Chunk size in plaintext bytes (`65536`) |
| 30 | 8 | Nonce prefix, random per file |
| 38 | … | Chunks |

The 38 header bytes are called `header` below.

## Chunks

The plaintext is cut into chunks of exactly `chunk size` bytes; the last chunk holds 0 to `chunk size` bytes
(an empty file is one empty last chunk). Chunk `i` (counting from 0) is stored as AES-256-GCM output, ciphertext
followed by a 16-byte tag, with:

- **nonce** (12 bytes) = nonce prefix ‖ `i` as 4 bytes
- **associated data** = `header` ‖ `i` as 4 bytes ‖ final flag (1 byte: `1` for the last chunk, else `0`)

A reader takes `chunk size + 16` bytes at a time; a chunk is the last one when fewer bytes are left, or when the
stream ends right after it.

## Why this shape

- Authenticating the header, the chunk index and the final flag with every chunk means that editing the header,
  reordering, dropping, duplicating or truncating chunks, or appending data all fail authentication (this is the
  "STREAM" construction). Decryption output for a chunk is only released after its tag checks.
- A fresh random salt and nonce prefix per file means the same password never reuses a key/nonce pair; 2³² chunks
  of 64 KiB (256 TiB) per file is far beyond any file on a phone.
- The work factor sits in the header, so it can be raised later without a new format version. Readers refuse
  values outside the accepted range so a crafted file cannot make key derivation run for hours.
- PBKDF2-HMAC-SHA256 is available on every Android version we support (API 26+) without native code. A later
  version may switch to Argon2id with a new KDF id.

## Handling of passwords

The password is typed into a dialog, handed to the task as a `CharArray` and cleared when the task ends; the key
bytes are cleared after use and `PBEKeySpec.clearPassword()` is called. Passwords are never saved, logged or put in
task titles. Compose text fields hold the typed text as a `String` while the dialog is open, which can't be
wiped; it becomes unreachable once the dialog closes.

A wrong password is reported as "Wrong password, or the file is damaged" (the first chunk fails to authenticate)
and leaves no partial output file.

# Vaults (`core:vault`, M9)

A vault is a folder on any backend whose file names and contents are encrypted under one password. The code is
`core/vault/src/main/kotlin/dev/strata/files/vault/VaultFormat.kt`; `VaultTest` covers round trips at chunk edges,
offset reads, tampering, truncation, chunk swaps, wrong passwords and password changes.

## Key file `vault.strata` (86 bytes)

| Offset | Size | Field |
|-------:|-----:|-------|
| 0 | 4 | Magic `SFVK` |
| 4 | 1 | Version `1` |
| 5 | 1 | Key derivation `1` = PBKDF2-HMAC-SHA256 (same accepted range as `.senc`, written as 600,000) |
| 6 | 4 | Iterations |
| 10 | 16 | Salt |
| 26 | 12 | Nonce |
| 38 | 48 | The 32-byte master key, AES-256-GCM under the password key, with bytes 0–25 as associated data |

Changing the password rewrites only this file. The master key never leaves memory unwrapped; three keys are derived
from it with HMAC-SHA256 over fixed labels: one for contents, one for names, one for name nonces.

## Names

Each path segment is stored as lowercase base32 (RFC 4648 alphabet, no padding) of `nonce ‖ AES-256-GCM(name)`,
where the 12-byte nonce is the first bytes of HMAC-SHA256(name-nonce key, UTF-8 name) and the associated data is
the label `strata-vault name v1`. The same name therefore always gets the same stored name (a synthetic-IV
construction), so a path maps to its stored path without listing folders, and different names never share a nonce.
What this shows to someone holding the folder: the tree's shape, file sizes (rounded to chunks plus 29 bytes),
times, and that two items in different folders have the same name. Names are limited to 131 UTF-8 bytes so stored
names stay within 255 characters. Lowercase base32 keeps distinct names distinct on case-insensitive storage.

## Contents

A stored file is a 13-byte header (`SFVF`, version `1`, an 8-byte random nonce prefix) and chunks of 64 KiB of
plaintext, each AES-256-GCM under the contents key with nonce = prefix ‖ chunk index (4 bytes) and associated data
= header ‖ chunk index ‖ final flag, exactly as in `.senc`. A file whose size is a multiple of 64 KiB ends with a
full final chunk; an empty file is one empty final chunk. The plaintext size follows from the stored size, and a
read can start at any chunk, which is how videos in a vault stream and seek.

## In the app

Unlocked keys live only in `VaultFileSystem` in memory and are wiped when a vault is locked, when the app lock
locks, and after five minutes with the app in the background. Files opened in other apps or in viewers that need a
file get a decrypted copy in the app's private cache, deleted when the vault locks.
