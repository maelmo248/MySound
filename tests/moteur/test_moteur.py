"""
Tests du moteur YouTube (app/src/main/assets/engine.py), sans téléphone ni internet.

    python3 tests/moteur/test_moteur.py <fichier yt-dlp officiel>
"""
import json
import os
import queue
import subprocess
import sys
import tempfile
import threading
import time
import unittest

YT_DLP = os.path.abspath(sys.argv.pop(1))
HERE = os.path.dirname(os.path.abspath(__file__))
URL = 'https://www.youtube.com/watch?v=dQw4w9WgXcQ'
SIZE = 3 * 1024 * 1024


class Moteur:
    def __init__(self, work, **rules):
        self.work = work
        self.rules(**rules)
        self.process = subprocess.Popen(
            [sys.executable, os.path.join(HERE, 'faux_youtube.py'), YT_DLP, work],
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True, encoding='utf-8')
        self.messages = queue.Queue()
        threading.Thread(target=self._read, daemon=True).start()
        self.last_id = 0
        self.logs = []
        assert self.messages.get(timeout=30)['event'] == 'ready'

    def _read(self):
        for line in self.process.stdout:
            self.messages.put(json.loads(line))

    def rules(self, **rules):
        with open(os.path.join(self.work, 'regles.json'), 'w', encoding='utf-8') as f:
            json.dump(rules, f)

    def journal(self):
        path = os.path.join(self.work, 'journal.txt')
        if not os.path.exists(path):
            return []
        with open(path, encoding='utf-8') as f:
            names = f.read().split()
        os.remove(path)
        return list(dict.fromkeys(names))

    def send(self, cmd, **values):
        self.last_id += 1
        self.process.stdin.write(json.dumps({'id': self.last_id, 'cmd': cmd, **values}) + '\n')
        self.process.stdin.flush()
        return self.last_id

    def cancel(self, job):
        self.process.stdin.write(json.dumps({'id': job, 'cmd': 'cancel'}) + '\n')
        self.process.stdin.flush()

    def answer(self, job):
        """Réponse finale ; les étapes sont gardées dans self.logs."""
        self.logs = []
        while True:
            message = self.messages.get(timeout=30)
            if message.get('id') != job:
                continue
            if message['event'] in ('result', 'error'):
                return message
            self.logs.append(message)

    def fetch(self, name='x', url=URL):
        return self.answer(self.send('fetch', url=url, out=os.path.join(self.work, name), urgent=True))

    def close(self):
        self.process.stdin.close()
        self.process.wait(10)
        self.process.stdout.close()


class Tests(unittest.TestCase):
    def setUp(self):
        self.folder = tempfile.TemporaryDirectory()
        self.moteur = None

    def tearDown(self):
        if self.moteur:
            self.moteur.close()
        self.folder.cleanup()

    def start(self, **rules):
        self.moteur = Moteur(self.folder.name, **rules)
        return self.moteur

    def fast_client(self):
        """Le client que cette version de yt-dlp utilise pour la méthode rapide."""
        self.assertFetched(self.moteur.fetch('0'))
        return self.moteur.journal()[0]

    def assertFetched(self, answer):
        self.assertEqual('result', answer['event'], answer)
        self.assertEqual(SIZE, os.path.getsize(answer['path']))

    def test_tout_va_bien(self):
        m = self.start()
        answer = m.fetch()
        self.assertFetched(answer)
        self.assertEqual(('Musique test', 'Artiste', 200), (answer['title'], answer['uploader'], answer['duration']))
        self.assertEqual(1, len(m.journal()))
        self.assertTrue(any(l['event'] == 'file' for l in m.logs))

    def test_methode_rapide_refusee_puis_mise_de_cote(self):
        m = self.start()
        fast = self.fast_client()
        m.rules(refuse=[fast])
        self.assertFetched(m.fetch('a'))
        self.assertEqual(fast, m.journal()[0])
        # La fois suivante, on ne perd plus de temps avec ce qui est refusé
        self.assertFetched(m.fetch('b'))
        self.assertNotIn(fast, m.journal())

    def test_methode_complete_seulement_si_elle_est_preparee(self):
        m = self.start()
        m.rules(refuse=[self.fast_client()])
        self.assertFetched(m.fetch('a'))
        self.assertIn('élargie', m.logs[-1]['text'])
        prepared = os.path.join(self.folder.name, 'cache/yt-dlp/challenge-solver')
        os.makedirs(prepared)
        open(os.path.join(prepared, 'player,3Atest.json'), 'w').close()
        self.assertFetched(m.fetch('b'))
        self.assertIn('complète', m.logs[-1]['text'])

    def test_refus_retenu_apres_redemarrage(self):
        m = self.start()
        fast = self.fast_client()
        m.rules(refuse=[fast])
        self.assertFetched(m.fetch('a'))
        m.close()
        m = self.start(refuse=[fast])
        m.journal()
        self.assertFetched(m.fetch('b'))
        self.assertNotIn(fast, m.journal())

    def test_clients_par_defaut_tous_refuses(self):
        m = self.start(refuse=['VISIONOS', 'TVHTML5', 'WEB'])
        self.assertFetched(m.fetch())

    def test_plus_aucun_format_rapide(self):
        m = self.start()
        m.rules(sans_format=[self.fast_client()])
        self.assertFetched(m.fetch())

    def test_une_video_speciale_ne_penalise_pas_les_autres(self):
        m = self.start(erreur='Requested format is not available')
        self.assertEqual('youtube', m.fetch()['kind'])
        m.rules()
        self.assertFetched(m.fetch())
        self.assertIn('rapide', m.logs[-1]['text'])

    def test_direct(self):
        self.assertEqual('live', self.start(direct=True).fetch()['kind'])

    def test_tout_est_refuse(self):
        m = self.start(refuse=['VISIONOS', 'TVHTML5', 'WEB', 'MWEB', 'ANDROID', 'IOS', 'ANDROID_VR', 'IOS_PRODUCER',
                               'WEB_EMBEDDED_PLAYER', 'WEB_REMIX', 'WEB_CREATOR', 'TVHTML5_SIMPLY',
                               'TVHTML5_SIMPLY_EMBEDDED_PLAYER', 'ANDROID_MUSIC', 'ANDROID_CREATOR',
                               'ANDROID_PRODUCER', 'IOS_MUSIC', 'IOS_CREATOR'])
        started = time.time()
        answer = m.fetch()
        self.assertEqual(('error', 'refused'), (answer['event'], answer['kind']), m.logs)
        self.assertLess(time.time() - started, 20)
        # Quand YouTube accepte à nouveau, ça remarche tout de suite
        m.rules()
        self.assertFetched(m.fetch('b'))

    def test_video_privee_n_insiste_pas(self):
        m = self.start(erreur='Private video. Sign in if you have been granted access')
        answer = m.fetch()
        self.assertEqual('private', answer['kind'])
        self.assertEqual(1, sum('échec' in l.get('text', '') for l in m.logs))

    def test_lien_puis_ecoute(self):
        m = self.start()
        info = m.answer(m.send('info', url=URL))
        self.assertEqual(('dQw4w9WgXcQ', 'Musique test'), (info['videoId'], info['title']))
        m.rules(erreur='ne doit pas être redemandé')
        self.assertFetched(m.fetch())

    def test_annulation(self):
        m = self.start(lent=0.05)
        job = m.send('fetch', url=URL, out=os.path.join(self.folder.name, 'x'))
        time.sleep(1)
        m.cancel(job)
        self.assertEqual('cancelled', m.answer(job)['kind'])

    def test_plusieurs_demandes_en_meme_temps(self):
        m = self.start(lent=0.01)
        for i in range(4):
            m.send('fetch', url=URL, out=os.path.join(self.folder.name, str(i)), urgent=i == 3)
        paths = set()
        while len(paths) < 4:
            message = m.messages.get(timeout=30)
            self.assertNotEqual('error', message['event'], message)
            if message['event'] == 'result':
                self.assertFetched(message)
                paths.add(message['path'])

    def test_coupure_reseau(self):
        m = self.start()
        answer = m.fetch(url='http://127.0.0.1:9/audio.m4a')
        self.assertEqual('network', answer['kind'], answer)

    def test_s_arrete_avec_l_appli(self):
        m = self.start()
        m.process.stdin.close()
        self.assertEqual(0, m.process.wait(5))


if __name__ == '__main__':
    unittest.main(verbosity=2)
