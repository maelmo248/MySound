"""
Lance engine.py avec un faux YouTube : le vrai yt-dlp choisit ses clients comme d'habitude, mais les
infos et les fichiers viennent d'un petit serveur local, qui peut refuser (403) les clients voulus.
"""
import http.server
import json
import os
import sys
import threading
import urllib.parse

sys.path.insert(0, os.path.join(os.path.dirname(__file__), '../../app/src/main/assets'))
import engine

YT_DLP, WORK = sys.argv[1], sys.argv[2]
RULES = os.path.join(WORK, 'regles.json')
JOURNAL = os.path.join(WORK, 'journal.txt')
AUDIO = bytes(range(256)) * 4 * 1024 * 3  # 3 Mo


def rules():
    with open(RULES, encoding='utf-8') as f:
        return json.load(f)


class Server(http.server.BaseHTTPRequestHandler):
    protocol_version = 'HTTP/1.1'

    def log_message(self, *args):
        pass

    def do_GET(self):
        client = urllib.parse.parse_qs(urllib.parse.urlparse(self.path).query)['c'][0]
        with open(JOURNAL, 'a', encoding='utf-8') as f:
            f.write(client + '\n')
        r = rules()
        start, end = 0, len(AUDIO) - 1
        if 'Range' in self.headers:
            a, b = self.headers['Range'].split('=')[1].split('-')
            start, end = int(a), min(int(b) if b else end, end)
        if client in r.get('refuse', []):
            self.send_response(403)
            self.send_header('Content-Length', '0')
            self.end_headers()
            return
        self.send_response(206)
        self.send_header('Content-Range', f'bytes {start}-{end}/{len(AUDIO)}')
        self.send_header('Content-Length', str(end - start + 1))
        self.end_headers()
        data, pause = AUDIO[start:end + 1], r.get('lent', 0)
        for i in range(0, len(data), 64 * 1024):
            self.wfile.write(data[i:i + 64 * 1024])
            if pause:
                threading.Event().wait(pause)


server = http.server.ThreadingHTTPServer(('127.0.0.1', 0), Server)
threading.Thread(target=server.serve_forever, daemon=True).start()
base = f'http://127.0.0.1:{server.server_port}/audio'

engine.load_yt_dlp(YT_DLP)
from yt_dlp.extractor.youtube import YoutubeIE
from yt_dlp.extractor.youtube._base import INNERTUBE_CLIENTS
from yt_dlp.utils import ExtractorError


def fake_extract(self, url):
    r = rules()
    if r.get('erreur'):
        raise ExtractorError(r['erreur'], expected=True)
    formats = []
    for client in self._get_requested_clients(url, {}, False):
        name = INNERTUBE_CLIENTS[client]['INNERTUBE_CONTEXT']['client']['clientName']
        if name in r.get('sans_format', []):
            continue
        formats.append({'format_id': f'140-{client}', 'url': f'{base}?c={name}&itag=140', 'ext': 'm4a',
                        'vcodec': 'none', 'acodec': 'mp4a.40.2', 'abr': 128, 'filesize': len(AUDIO),
                        'downloader_options': {'http_chunk_size': 1 << 20}})
    return {'id': self._match_id(url), 'title': 'Musique test', 'channel': 'Artiste', 'duration': 200,
            'thumbnail': 'https://exemple/image.jpg', 'formats': formats, 'is_live': r.get('direct', False)}


YoutubeIE._real_extract = fake_extract
qjs = os.path.join(WORK, 'qjs')
with open(qjs, 'w') as f:
    f.write('#!/bin/sh\necho "QuickJS version 2025-04-26"\nexit 1\n')
os.chmod(qjs, 0o755)
engine.start(os.path.join(WORK, 'cache'), qjs)
