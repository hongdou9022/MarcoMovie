"""Generate a disposable local TLS CA and server certificate."""
from pathlib import Path
from datetime import datetime, timedelta, timezone
from ipaddress import ip_address
from cryptography import x509
from cryptography.x509.oid import NameOID
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import rsa
import sys

root = Path(__file__).resolve().parents[3]/"build/al14-lab"
root.mkdir(parents=True,exist_ok=True)
if any((root/name).exists() for name in ("ca.pem","server.pem","server-key.pem")):raise SystemExit("Refusing to overwrite existing fixture TLS files. Reuse this local trust context.")
hosts = ["127.0.0.1","localhost"]
now = datetime.now(timezone.utc)
def key():
    return rsa.generate_private_key(public_exponent=65537, key_size=2048)
def name(value):
    return x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, value)])
ca_key, server_key = key(), key()
ca_name = name("CloudTV disposable test CA")
def base(subject, issuer, public):
    return x509.CertificateBuilder().subject_name(subject).issuer_name(issuer).public_key(public).serial_number(x509.random_serial_number()).not_valid_before(now-timedelta(days=1)).not_valid_after(now+timedelta(days=14))
ca = base(ca_name, ca_name, ca_key.public_key()).add_extension(x509.BasicConstraints(ca=True,path_length=0),critical=True).sign(ca_key,hashes.SHA256())
names=[]
for host in hosts:
    try: names.append(x509.IPAddress(ip_address(host)))
    except ValueError: names.append(x509.DNSName(host))
cert = base(name("CloudTV local test"), ca_name, server_key.public_key()).add_extension(x509.SubjectAlternativeName(names),critical=False).add_extension(x509.BasicConstraints(ca=False,path_length=None),critical=True).add_extension(x509.ExtendedKeyUsage([x509.oid.ExtendedKeyUsageOID.SERVER_AUTH]),critical=False).sign(ca_key,hashes.SHA256())
(root/"ca.pem").write_bytes(ca.public_bytes(serialization.Encoding.PEM))
(root/"server.pem").write_bytes(cert.public_bytes(serialization.Encoding.PEM))
(root/"server-key.pem").write_bytes(server_key.private_bytes(serialization.Encoding.PEM,serialization.PrivateFormat.PKCS8,serialization.NoEncryption()))
