"""Build the offline country index from iptoasn-country-num.csv (see deploy/README.md)."""
import csv
import gzip
import sys
from pathlib import Path

out = Path(__file__).resolve().parents[1] / "backend/src/main/resources/geo"
out.mkdir(exist_ok=True)
tables = {4: bytearray(), 16: bytearray()}
previous = -1
with open(sys.argv[1], encoding="ascii", newline="") as stream:
    for low, high, country in csv.reader(stream):
        first, last = int(low), int(high)
        if not (previous < first <= last and len(country) == 2 and country.isalpha()):
            raise ValueError("Invalid or overlapping range")
        previous = last
        width = 4 if first < 2**32 else 16
        tables[width].extend(first.to_bytes(width, "big") + last.to_bytes(width, "big") + country.encode("ascii"))
if not all(tables.values()):
    raise ValueError("Expected IPv4 and IPv6 ranges")
for width, data in tables.items():
    name = "ipv4" if width == 4 else "ipv6"
    (out / (name + ".gz")).write_bytes(gzip.compress(data, compresslevel=6, mtime=0))
