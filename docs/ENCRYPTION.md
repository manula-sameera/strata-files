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
