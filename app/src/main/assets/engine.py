"""
Moteur YouTube de MySound : garde yt-dlp allumé et lui transmet les demandes de l'appli.

RÈGLE D'OR : ce fichier ne contient RIEN de propre à YouTube (aucun nom de « client », aucune
version, aucune adresse d'API). C'est yt-dlp qui choisit comment parler à YouTube, et yt-dlp se
met à jour tout seul. C'est ce qui permet à l'appli de durer sans être modifiée.

Lancement :  python engine.py <fichier yt-dlp> <dossier de cache> <moteur JavaScript>
Contrôle  :  python engine.py --check <fichier yt-dlp>      (affiche sa version, ou échoue)

Dialogue avec YtDlpEngine.kt : une ligne JSON par message.
  demandes : {"id":1, "cmd":"list",  "url":..., "limit":15}
             {"id":2, "cmd":"info",  "url":...}
             {"id":3, "cmd":"fetch", "url":..., "out":<début du chemin>, "urgent":true}
             {"id":3, "cmd":"cancel"}
  réponses : {"event":"ready", "version":...}   puis, pour chaque demande, des
             {"id":3, "event":"log"|"file"|"progress", ...} et enfin
             {"id":3, "event":"result", ...} ou {"id":3, "event":"error", "kind":..., "message":...}
"""
import json
import os
import re
import sys
import threading
import time

HOUR = 3600
IDLE_EXIT_SECONDS = 15 * 60       # sans demande pendant 15 min, le moteur s'éteint (mémoire libérée)
REFUSED_SECONDS = 6 * HOUR        # durée pendant laquelle on évite une méthode que YouTube refuse
INFO_REUSE_SECONDS = 10 * 60      # infos d'un lien collé, réutilisées si on l'écoute ensuite
PREPARE_EVERY_SECONDS = 24 * HOUR

AUDIO_FORMAT = ('bestaudio[ext=m4a][protocol^=http]/bestaudio[ext=m4a]/'
                'bestaudio[protocol^=http]/bestaudio/best[height<=480]/best')

# La sortie standard est réservée au dialogue avec l'appli : tout le reste part sur l'autre sortie.
_channel = os.fdopen(os.dup(1), 'w', encoding='utf-8', buffering=1)
os.dup2(2, 1)
_send_lock = threading.Lock()


def send(message):
    with _send_lock:
        _channel.write(json.dumps(message) + '\n')
        _channel.flush()


class Job:
    """Une demande de l'appli."""

    def __init__(self, request):
        self.id = request['id']
        self.request = request
        self.urgent = bool(request.get('urgent'))
        self.cancelled = False
        self.format_url = None  # adresse choisie par yt-dlp (sert à savoir qui a été refusé)

    def emit(self, event, **values):
        send({'id': self.id, 'event': event, **values})

    def log(self, text):
        self.emit('log', text=text)

    def check(self):
        if self.cancelled:
            raise yt_dlp.utils.DownloadCancelled('annulé')


# ------------------------------------------------------------------------------ mémoire

class Memory:
    """Petit fichier qui retient ce que YouTube refuse en ce moment (oublié après quelques heures)."""

    def __init__(self, path):
        self._path = path
        self._lock = threading.Lock()
        try:
            with open(path, encoding='utf-8') as f:
                self._until = {str(k): float(v) for k, v in json.load(f).items()}
        except Exception:
            self._until = {}

    def active(self, key):
        # « until » trop lointain = horloge du téléphone changée : on n'en tient pas compte
        return 0 < self._until.get(key, 0) - time.time() <= 48 * HOUR

    def keys(self, prefix):
        return sorted(k[len(prefix):] for k in list(self._until) if k.startswith(prefix) and self.active(k))

    def remember(self, key, seconds):
        with self._lock:
            self._save({**self._until, key: time.time() + seconds})

    def forget(self, *prefixes):
        with self._lock:
            self._save({k: v for k, v in self._until.items() if not k.startswith(prefixes)})

    def _save(self, until):
        self._until = until
        try:
            with open(self._path + '.tmp', 'w', encoding='utf-8') as f:
                json.dump(until, f)
            os.replace(self._path + '.tmp', self._path)
        except OSError:
            pass


class Turnstile:
    """Une seule question à YouTube à la fois ; l'écoute passe devant les téléchargements."""

    def __init__(self):
        self._condition = threading.Condition()
        self._busy = False
        self._urgent_waiting = 0

    def enter(self, job):
        with self._condition:
            self._urgent_waiting += job.urgent
            try:
                while self._busy or (self._urgent_waiting and not job.urgent):
                    job.check()
                    self._condition.wait(0.5)
                self._busy = True
            finally:
                self._urgent_waiting -= job.urgent

    def leave(self):
        with self._condition:
            self._busy = False
            self._condition.notify_all()


# ------------------------------------------------------------------------------ yt-dlp

class Logger:
    """Transmet à l'appli les avertissements et erreurs de yt-dlp, et permet d'annuler."""

    def __init__(self, job):
        self._job = job

    def debug(self, message):
        self._job.check()

    info = debug

    def warning(self, message):
        if 'JavaScript runtime could be found' not in str(message):  # voulu : méthode rapide
            self._job.log('yt-dlp : ' + clean(message))

    def error(self, message):
        self._job.log('yt-dlp : ' + clean(message))


def clean(message):
    text = re.sub(r'\x1b\[[0-9;]*m', '', str(message)).strip()
    text = text.split('; please report this issue')[0].split('. Use --cookies')[0]
    return (text.splitlines() or [''])[0][:300]


def make_ydl(job, javascript=True, clients=None, **more):
    options = {
        'quiet': True,
        'noprogress': True,
        'logger': Logger(job),
        'cachedir': os.path.join(CACHE_DIR, 'yt-dlp'),
        'js_runtimes': {'quickjs': {'path': JS_RUNTIME}} if javascript else {},
        'socket_timeout': 15,
        'extractor_retries': 1,
        'noplaylist': True,
        **more,
    }
    if clients:
        options['extractor_args'] = {'youtube': {'player_client': clients}}
    ydl = yt_dlp.YoutubeDL(options)

    # Retient l'adresse choisie juste avant le téléchargement
    process_info = ydl.process_info

    def watched_process_info(info):
        job.format_url = info.get('url')
        return process_info(info)

    ydl.process_info = watched_process_info
    return ydl


class LiveVideo(Exception):
    """Un direct ne se termine jamais : impossible de le télécharger."""


# Erreurs pour lesquelles essayer une autre méthode ne changerait rien
FINAL_KINDS = ('cancelled', 'storage', 'private', 'age', 'live', 'network')


def error_chain(error):
    """L'erreur et toutes celles qui l'ont provoquée."""
    seen, todo = [], [error]
    while todo:
        e = todo.pop(0)
        if not isinstance(e, BaseException) or e in seen:
            continue
        seen.append(e)
        exc_info = getattr(e, 'exc_info', None)
        if isinstance(exc_info, tuple) and len(exc_info) > 1:
            todo.append(exc_info[1])
        todo += [getattr(e, 'cause', None), e.__cause__, e.__context__]
    return seen


def classify(error):
    """
    Type d'erreur : cancelled, storage, private, age, live, network (inutile d'insister),
    refused (YouTube refuse l'adresse), unavailable et youtube (une autre méthode peut marcher).
    """
    chain = error_chain(error)
    text = ' '.join(str(e) for e in chain).lower()
    if any(isinstance(e, yt_dlp.utils.DownloadCancelled) for e in chain):
        return 'cancelled'
    if any(isinstance(e, LiveVideo) for e in chain):
        return 'live'
    if any(isinstance(e, OSError) and e.errno == 28 for e in chain) or 'no space left' in text:
        return 'storage'
    status = next((e.status for e in chain if isinstance(e, HTTPError)), None)
    if status in (403, 410):
        return 'refused'
    if 'private video' in text or 'members-only' in text or 'join this channel' in text:
        return 'private'
    if 'confirm your age' in text or 'age-restricted' in text:
        return 'age'
    if status is None and any(isinstance(e, TransportError) for e in chain):
        return 'network'
    if 'video unavailable' in text or 'not available' in text and 'format' not in text or 'removed' in text:
        return 'unavailable'
    return 'youtube'


def client_names(format_url):
    """Les noms yt-dlp des « clients » qui ont pu fournir cette adresse (lus DANS yt-dlp)."""
    match = re.search(r'[?&]c=([^&]+)', format_url or '')
    if not match:
        return []
    try:
        from yt_dlp.extractor.youtube._base import INNERTUBE_CLIENTS
        return [name for name, values in INNERTUBE_CLIENTS.items()
                if values['INNERTUBE_CONTEXT']['client']['clientName'].upper() == match.group(1).upper()]
    except Exception:
        return []


def next_method(tried, last_kind):
    """
    La prochaine façon de demander, de la plus rapide à la plus tenace, ou None. Aucune ne nomme un
    « client » : « rapide » et « complète » sont les deux choix par défaut de yt-dlp, sans et avec
    JavaScript. Ceux que YouTube vient de refuser (retenus dans [memory]) sont laissés de côté.
    « élargie » évite la longue attente de « complète » tant que celle-ci n'est pas préparée.
    """
    names = [name for name, _ in tried]
    if not memory.active('fast'):
        # Un refus est souvent passager : la méthode rapide a droit à un 2e essai
        if not tried or (names == ['rapide'] and last_kind == 'refused'):
            return 'rapide', {'javascript': False}
    refused = ['-' + client for client in memory.keys('client:')]
    if 'élargie' not in names and 'complète' not in names and not is_full_method_prepared():
        return 'élargie', {'javascript': False, 'clients': ['all', *refused]}
    full = ('complète', {'clients': ['default', *refused]} if refused else {})
    if full not in tried and names.count('complète') < 3 and 'tous les moyens' not in names:
        return full
    everything = ('tous les moyens', {'clients': ['all', *refused]})
    if everything not in tried and names.count('tous les moyens') < 3:
        return everything
    return None


def try_methods(job, action):
    """Essaie [action] avec chaque méthode jusqu'à ce que l'une marche."""
    tried, first_error, kind, fast_failed = [], None, None, False
    while method := next_method(tried, kind):
        name, options = method
        tried.append(method)
        job.check()
        job.format_url = None
        started = time.time()
        try:
            result = action(options)
            job.log(f'méthode {name} : OK en {time.time() - started:.1f} s')
            if fast_failed and name != 'rapide':
                # Une autre méthode a marché : la rapide est bien en cause, on s'en passe un moment
                memory.remember('fast', REFUSED_SECONDS)
            return result
        except Exception as error:
            kind = classify(error)
            job.log(f'méthode {name} : échec ({kind}) en {time.time() - started:.1f} s')
            if kind in FINAL_KINDS:
                raise
            first_error = first_error or error
            fast_failed = fast_failed or (name == 'rapide' and kind != 'unavailable')
            if kind == 'refused' and (name != 'rapide' or len(tried) == 2):
                for client in client_names(job.format_url):
                    memory.remember('client:' + client, REFUSED_SECONDS)
    # Tout a échoué : on oublie les refus, pour repartir de zéro à la prochaine demande
    memory.forget('fast', 'client:')
    raise first_error


# ------------------------------------------------------------------------------ demandes

def thumbnail_of(info):
    if info.get('thumbnail'):
        return info['thumbnail']
    thumbnails = [t['url'] for t in info.get('thumbnails') or [] if t.get('url')]
    return thumbnails[-1] if thumbnails else None


def describe(info):
    return {
        'videoId': info['id'],
        'title': info.get('title') or 'Titre inconnu',
        'uploader': info.get('uploader') or info.get('channel') or '',
        'thumbnail': thumbnail_of(info),
        'duration': int(info.get('duration') or 0),
    }


def do_list(job):
    """Résultats d'une recherche ou musiques d'une playlist, sans ouvrir chaque vidéo."""
    limit = int(job.request.get('limit') or 50)
    with make_ydl(job, extract_flat='in_playlist', playlistend=limit, noplaylist=False) as ydl:
        info = ydl.extract_info(job.request['url'], download=False)
    entries = [e for e in (info or {}).get('entries') or []
               if e and e.get('id') and e.get('title') not in ('[Private video]', '[Deleted video]')]
    return {'entries': [describe(e) for e in entries[:limit]]}


_recent_infos = {}  # adresse -> (moment, infos)


def ask_youtube(job, ydl, url):
    """Demande les infos d'une vidéo (une à la fois), ou reprend celles demandées juste avant."""
    turnstile.enter(job)
    try:
        info = ydl.extract_info(url, download=False, process=False)
    finally:
        turnstile.leave()
    # Une adresse peut renvoyer vers une autre (« url ») : yt-dlp la suit
    for _ in range(3):
        if not info or info.get('_type') not in ('url', 'url_transparent'):
            break
        info = ydl.extract_info(info['url'], download=False, process=False, ie_key=info.get('ie_key'))
    if not info:
        raise yt_dlp.utils.DownloadError('Réponse vide')
    return info


def do_info(job):
    """Titre, chaîne, image et durée d'un lien collé."""
    url = job.request['url']

    def action(options):
        with make_ydl(job, ignore_no_formats_error=True, **options) as ydl:
            return ask_youtube(job, ydl, url)

    info = try_methods(job, action)
    if info.get('formats'):
        _recent_infos.clear()
        _recent_infos[url] = (time.time(), info)
    return describe(info)


def do_fetch(job):
    """
    Télécharge l'audio d'une vidéo. Le fichier grandit au fur et à mesure : l'appli peut le lire
    pendant qu'il arrive. C'est yt-dlp qui télécharge, donc lui qui gère les règles de YouTube.
    """
    url = job.request['url']
    attempt = 0

    def action(options):
        nonlocal attempt
        attempt += 1
        announced = False
        last_progress = 0.0

        def on_progress(state):
            nonlocal announced, last_progress
            job.check()
            if not announced and state.get('filename'):
                announced = True
                job.emit('file', path=state['filename'])
            total = state.get('total_bytes') or state.get('total_bytes_estimate') or 0
            now = time.time()
            if total and now - last_progress > 0.2:
                last_progress = now
                job.emit('progress', percent=min(100.0, 100.0 * (state.get('downloaded_bytes') or 0) / total))

        template = job.request['out'].replace('%', '%%') + f'~{attempt}.%(ext)s'
        with make_ydl(job, format=AUDIO_FORMAT, outtmpl={'default': template}, nopart=True,
                      continuedl=False, overwrites=True, updatetime=False, fixup='never',
                      progress_hooks=[on_progress], **options) as ydl:
            asked_at, info = _recent_infos.pop(url, (0, None))
            if not info or time.time() - asked_at > INFO_REUSE_SECONDS:
                info = ask_youtube(job, ydl, url)
            if info.get('is_live') or info.get('live_status') in ('is_live', 'is_upcoming'):
                raise LiveVideo('Vidéo en direct')
            done = ydl.process_ie_result(info, download=True)
        path = ((done.get('requested_downloads') or [{}])[0]).get('filepath')
        if not path or not os.path.getsize(path):
            raise yt_dlp.utils.DownloadError('Aucun fichier reçu')
        return {'path': path, **describe(done)}

    global last_fetched_url
    result = try_methods(job, action)
    last_fetched_url = url
    return result


COMMANDS = {'list': do_list, 'info': do_info, 'fetch': do_fetch}


# ------------------------------------------------------------------------------ préparation

last_fetched_url = None


def is_full_method_prepared():
    """Un lecteur JavaScript de YouTube a-t-il déjà été étudié (voir prepare_full_method) ?"""
    try:
        return any(name.startswith('player') for name in os.listdir(SOLVER_DIR))
    except OSError:
        return False


def prepare_full_method():
    """
    Prépare à l'avance la méthode complète. Elle doit étudier le lecteur JavaScript de YouTube, ce
    qui est long sur un téléphone, mais seulement la première fois : le résultat est gardé. Faite
    au calme une fois par jour, elle est prête le jour où YouTube refuse la méthode rapide.
    """
    if not last_fetched_url or memory.active('prepared'):
        return
    memory.remember('prepared', PREPARE_EVERY_SECONDS)
    try:
        os.setpriority(os.PRIO_PROCESS, threading.get_native_id(), 15)  # ne gêne pas le téléphone
    except (OSError, AttributeError):
        pass
    job = Job({'id': 0, 'cmd': 'prepare'})
    started = time.time()
    try:
        with make_ydl(job) as ydl:
            ydl.extract_info(last_fetched_url, download=False, process=False)
        job.log(f'préparation de la méthode complète : OK en {time.time() - started:.1f} s')
    except Exception as error:
        job.log(f'préparation de la méthode complète : échec ({classify(error)})')
    clean_cache()


def clean_cache():
    """Garde seulement les 3 derniers lecteurs JavaScript étudiés (~5 Mo chacun)."""
    try:
        files = sorted((os.path.join(SOLVER_DIR, n) for n in os.listdir(SOLVER_DIR)), key=os.path.getmtime)
        for path in files[:-3]:
            os.remove(path)
    except OSError:
        pass


def keep_studied_player():
    """
    yt-dlp sait garder le résultat de l'étude du lecteur JavaScript, mais ne le fait pas par défaut
    (gros fichiers, jamais effacés ; ici clean_cache s'en charge). Simple accélération : si une
    future version n'a plus ce réglage, tout marche pareil, en plus lent.
    """
    try:
        from yt_dlp.extractor.youtube.jsc._builtin.ejs import EJSBaseJCP
        EJSBaseJCP._ENABLE_PREPROCESSED_PLAYER_CACHE = True
    except Exception:
        pass


# ------------------------------------------------------------------------------ boucle principale

jobs = {}
jobs_lock = threading.Lock()
last_activity = time.time()


def run(job):
    global last_activity
    try:
        job.check()
        answer = {'event': 'result', **COMMANDS[job.request['cmd']](job)}
    except BaseException as error:
        answer = {'event': 'error', 'kind': classify(error), 'message': clean(error) or type(error).__name__}
    with jobs_lock:
        jobs.pop(job.id, None)
        last_activity = time.time()
    send({'id': job.id, **answer})


def log_javascript():
    """Note dans le journal si le moteur JavaScript, nécessaire à la méthode complète, fonctionne."""
    job = Job({'id': 0, 'cmd': 'javascript'})
    try:
        with make_ydl(job) as ydl:
            found = next((r.info for r in ydl._js_runtimes.values() if r and r.info and r.info.supported), None)
        job.log(f'JavaScript : {found.name} {found.version}' if found else 'JavaScript : absent')
    except Exception as error:
        job.log(f'JavaScript : inconnu ({clean(error)})')


def background():
    """Prépare la méthode complète au calme, puis éteint le moteur quand il ne sert plus."""
    log_javascript()
    while True:
        time.sleep(5)
        with jobs_lock:
            quiet_for = 0 if jobs else time.time() - last_activity
        if quiet_for > 20:
            prepare_full_method()
        if quiet_for > IDLE_EXIT_SECONDS:
            os._exit(0)


def main():
    global last_activity
    threading.Thread(target=background, daemon=True).start()
    send({'event': 'ready', 'version': yt_dlp.version.__version__})
    for line in sys.stdin:
        try:
            request = json.loads(line)
        except ValueError:
            continue
        with jobs_lock:
            last_activity = time.time()
            if request['cmd'] == 'cancel':
                if request['id'] in jobs:
                    jobs[request['id']].cancelled = True
                continue
            job = jobs[request['id']] = Job(request)
        threading.Thread(target=run, args=(job,), daemon=True).start()
    os._exit(0)  # l'appli a été fermée


def load_yt_dlp(path):
    global yt_dlp, HTTPError, TransportError
    sys.path.insert(0, path)
    import yt_dlp
    import yt_dlp.version
    from yt_dlp.networking.exceptions import HTTPError, TransportError
    # Charge tout de suite la partie YouTube : la première demande n'aura pas à attendre
    with yt_dlp.YoutubeDL({'quiet': True, 'cachedir': False}) as ydl:
        ydl.get_info_extractor('Youtube')


def start(cache_dir, js_runtime):
    global CACHE_DIR, SOLVER_DIR, JS_RUNTIME, memory, turnstile
    CACHE_DIR, JS_RUNTIME = cache_dir, js_runtime
    SOLVER_DIR = os.path.join(CACHE_DIR, 'yt-dlp', 'challenge-solver')  # rempli par yt-dlp
    os.makedirs(CACHE_DIR, exist_ok=True)
    memory = Memory(os.path.join(CACHE_DIR, 'refus.json'))
    turnstile = Turnstile()
    keep_studied_player()
    main()


if __name__ == '__main__':
    if sys.argv[1] == '--check':
        load_yt_dlp(sys.argv[2])
        send({'event': 'ready', 'version': yt_dlp.version.__version__})
    else:
        load_yt_dlp(sys.argv[1])
        start(sys.argv[2], sys.argv[3])
