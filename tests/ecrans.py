"""
Ouvre l'appli sur l'Android branché (ou émulé), passe d'un écran à l'autre et vérifie qu'elle ne plante
pas. Les textes affichés sont écrits dans le journal. Lancé par tests/android.sh.
"""
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

APP = 'com.mysound.app'
APK = 'app/build/outputs/apk/debug/app-debug.apk'


def adb(*args):
    return subprocess.run(['adb', *args], capture_output=True, text=True, encoding='utf-8', timeout=120).stdout


def screen():
    """Les éléments affichés : (texte, x, y)."""
    for _ in range(5):
        adb('shell', 'uiautomator', 'dump', '/sdcard/ecran.xml')
        xml = adb('exec-out', 'cat', '/sdcard/ecran.xml')
        if xml.startswith('<?xml'):
            break
        time.sleep(1)
    items = []
    for node in ET.fromstring(xml).iter('node'):
        text = node.get('text') or node.get('content-desc')
        if text:
            x1, y1, x2, y2 = map(int, re.findall(r'\d+', node.get('bounds')))
            items.append((text, (x1 + x2) // 2, (y1 + y2) // 2))
    return items


def show(title):
    items = screen()
    print(f'──── {title} ────')
    for text, _, _ in items:
        print('   ', text.replace('\n', ' / ')[:150])
    sys.stdout.flush()
    if not adb('shell', 'pidof', APP).strip():
        sys.exit("L'appli a planté")
    return items


def tap(items, wanted):
    for text, x, y in items:
        if wanted in text:
            adb('shell', 'input', 'tap', str(x), str(y))
            time.sleep(3)
            return
    sys.exit(f'« {wanted} » introuvable à l\'écran')


def scroll_to(wanted):
    for _ in range(6):
        items = screen()
        if any(wanted in text for text, _, _ in items):
            return items
        adb('shell', 'input', 'swipe', '200', '900', '200', '450', '400')
        time.sleep(1)
    sys.exit(f'« {wanted} » introuvable à l\'écran')


adb('install', '-r', APK)
for permission in ('READ_EXTERNAL_STORAGE', 'WRITE_EXTERNAL_STORAGE'):
    adb('shell', 'pm', 'grant', APP, f'android.permission.{permission}')
adb('shell', 'am', 'start', '-W', '-n', f'{APP}/.MainActivity')
time.sleep(40)  # moteur préparé, puis Tops chargés

home = show('Accueil')
if any('Écouter' in text for text, _, _ in home):
    tap(home, 'Écouter')
    time.sleep(25)
    show('Après un appui sur « Écouter »')

tap(screen(), 'Paramètres')
tap(scroll_to('Vérifier maintenant'), 'Vérifier maintenant')
time.sleep(5)
show('Paramètres : moteur YouTube')
scroll_to('Mode développeur')
show('Paramètres : mode développeur')
adb('shell', 'input', 'keyevent', 'BACK')
time.sleep(2)
tap(screen(), 'Recherche')
show('Recherche')
print("L'appli s'ouvre et ses écrans s'affichent")
