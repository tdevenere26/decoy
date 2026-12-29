"""Server FTP esca. Scrive una riga JSON per ogni login e un segno di vita ogni 20 secondi."""
import json
import logging
from datetime import datetime, timezone

from pyftpdlib.authorizers import DummyAuthorizer
from pyftpdlib.handlers import FTPHandler
from pyftpdlib.ioloop import IOLoop
from pyftpdlib.servers import FTPServer

LOG = open("/var/log/decoy/ftp/events.jsonl", "a", buffering=1, encoding="utf-8")


def log(kind, **details):
    ts = datetime.now(timezone.utc).isoformat(timespec="milliseconds").replace("+00:00", "Z")
    LOG.write(json.dumps({"ts": ts, "type": kind, **details}) + "\n")


class Handler(FTPHandler):
    banner = "FTP archivio.corp.local"
    authorizer = DummyAuthorizer()
    auth_failed_timeout = 0

    def on_login_failed(self, username, password):
        log("login_failed", ip=self.remote_ip, user=username[:255])  # mai la password


logging.basicConfig(level=logging.WARNING)
log("alive")
IOLoop.instance().call_every(20, log, "alive")
FTPServer(("0.0.0.0", 21), Handler).serve_forever()
