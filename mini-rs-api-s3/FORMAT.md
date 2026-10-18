# Formato del file di mini-s3

Le due implementazioni (Java e Rust) leggono e scrivono **lo stesso file**: un server può ripartire
dal file scritto dall'altro.

Il file è testo UTF-8, una riga per record, campi separati da TAB, righe terminate da `\n`.
Si scrive solo in coda (append-only): all'avvio il server rilegge tutte le righe e l'ultimo record
di una chiave vince.

```
MINI-S3 1
B	<bucket>
P	<bucket>	<chiave>	<content-type>	<etag>	<lastModifiedMillis>	<corpo-base64>
D	<bucket>	<chiave>
X	<bucket>
```

| Record | Significato |
| --- | --- |
| `MINI-S3 1` | Intestazione, sempre la prima riga. Il numero è la versione del formato. |
| `B` | Bucket creato (CreateBucket). I bucket esistono anche implicitamente al primo oggetto. |
| `P` | Oggetto scritto (PutObject): sostituisce la versione precedente. |
| `D` | Oggetto cancellato (DeleteObject). |
| `X` | Bucket vuoto cancellato (DeleteBucket). |

- `<bucket>`, `<chiave>` e `<content-type>` sono codificati in percent-encoding (RFC 3986): ogni byte
  UTF-8 fuori da `A-Z a-z 0-9 - . _ ~ /` diventa `%XX` maiuscolo. Così TAB, a capo e `%` non
  compaiono mai in chiaro.
- `<etag>` è l'MD5 esadecimale minuscolo del corpo, senza virgolette.
- `<lastModifiedMillis>` è il momento della scrittura in millisecondi dall'epoca Unix (UTC).
- `<corpo-base64>` è il corpo in Base64 standard (RFC 4648, con `=`); vuoto per un oggetto vuoto.
- Un'ultima riga incompleta (crash durante la scrittura) viene ignorata e scartata alla compattazione.
- **Compattazione**: all'avvio, se le righe superate sono più di quelle vive, il server riscrive il file
  con i soli record vivi in un file temporaneo e lo sostituisce in modo atomico.
