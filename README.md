# Storage

Plugin Paper untuk memindahkan **gear** pemain antar realm (mis. skyblock ⇄ survival) lewat database MariaDB.

- Dua arah, hanya milik pemain sendiri (per nama pemain, huruf kecil; Bedrock lewat Floodgate sudah punya prefix sendiri).
- Lewat GUI: `/storage`. Klik item di inventory sendiri untuk menyimpan, klik item di GUI untuk mengambil.
- Hanya gear (armor, senjata, tool; atur di `config.yml` bagian `gear`).
- Item disimpan utuh (NBT/PDC, termasuk item Slimefun). Pengambilan atomik (`DELETE ... WHERE id=? AND owner=?`) sehingga tidak bisa duplikat antar realm.

## Pasang
1. Buat database dan user MariaDB.
2. Taruh `SF_Storage-*.jar` di `plugins/` di semua server, isi `database.*` yang sama di `config.yml`.
3. Ubah `realm` per server (mis. `skyblock`, `survival`).
4. `/storage` (izin `storage.use`), `/storage reload` (izin `storage.admin`).

Build: `mvn package` (JDK 21).
