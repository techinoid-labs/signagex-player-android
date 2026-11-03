"""Enrolled site installer. Requires an authorized, trusted ADB connection and Android build tools."""
import argparse
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import time
import xml.etree.ElementTree as ET

PACKAGE = 'com.signagex.ai'
TARGET = 13
DIGEST = 'c3cdb74d4f92750c44fd2f2a64f1c53f843f036ca76abc862e256cb793e2e797'
SIGNER = 'c2fcc3bef14ac9f9f080a3c6abbc5fefb1e0cb4ae08dd30aa0937b0b4b3f0495'
URL = 'https://signagex.ai/apk/signagex-ai-production-1.0.13.apk'
API = 'https://api.signagex.ai/v1/android-ota/installer/poll'


class Refused(Exception):
    pass


def run(*args, timeout=45):
    return subprocess.check_output(args, timeout=timeout, stderr=subprocess.DEVNULL).decode().strip()


def digest(data):
    return hashlib.sha256(data).hexdigest()


def read_apk(path):
    manifest = run('aapt', 'dump', 'badging', str(path))
    signature = run('apksigner', 'verify', '--print-certs', str(path))
    if re.findall(r'certificate SHA-256 digest: ([0-9a-f]+)', signature) != [SIGNER]:
        raise Refused('Unrecognized signing certificate')
    m = re.search(r"^package: name='com\.signagex\.ai' versionCode='(\d+)'", manifest)
    if not m:
        raise Refused('Unexpected application package')
    return int(m[1])


class Device:
    def __init__(self, serial, code):
        self.serial = serial
        self.code = code
        self.target, self.digest, self.url = TARGET, DIGEST, URL
        if code == '3e02f2':
            self.target = 14
            self.digest = 'c1ab263d24b68f527f3ea819cddb76a2627bb932685105fec80419d41404be0e'
            self.url = 'https://norwin.sfo3.digitaloceanspaces.com/player-releases/production/android-pilot/signagex-ai-production-1.0.14.apk'
        self.verified = None

    def adb(self, *args, timeout=45):
        return run('adb', '-s', self.serial, *args, timeout=timeout)

    def prefs(self):
        path = '/data/data/com.signagex.ai/shared_prefs/norwin.sole.local.memory.xml'
        if self.adb('shell', 'id', '-u') == '0':
            xml = self.adb('exec-out', 'cat', path)
        else:
            try:
                xml = self.adb('exec-out', 'su', '-c', 'cat ' + path)
            except subprocess.CalledProcessError:
                xml = ''
            if not xml.lstrip().startswith('<'):
                # Rockchip Android 11 uses the numeric-UID form of su.
                xml = self.adb('exec-out', 'su', '0', 'cat', path)
        values = {v.get('name'): v.text for v in ET.fromstring(xml)}
        details = json.loads(values.get('device.details') or '{}')
        if values.get('device.details.code') != self.code or details.get('paired') is not True:
            raise Refused('Player identity or pairing could not be verified')
        playlist = values.get('device.details.playlist') or ''
        if playlist:
            obj = json.loads(playlist)
            data = obj.get('data') if isinstance(obj, dict) else None
            if not isinstance(data, dict) or not isinstance(data.get('playerCampaigns'), list) or (obj.get('action') or data.get('playback_type')) != 'publish_campaign':
                raise Refused('Saved playlist format needs review before updating')
        return digest(playlist.encode())

    def inspect(self, folder):
        state = self.adb('shell', 'dumpsys', 'package', PACKAGE)
        version = re.search(r'\bversionCode=(\d+)', state)
        if not version:
            raise Refused('SignageX is not installed')
        paths = self.adb('shell', 'pm', 'path', PACKAGE).splitlines()
        if len(paths) != 1 or not paths[0].startswith('package:/'):
            raise Refused('Unsupported installation format')
        key = (paths[0], re.findall(r'lastUpdateTime=.*', state), int(version[1]))
        if self.verified != key:
            installed = folder / 'installed.apk'
            self.adb('pull', paths[0][8:], str(installed))
            if read_apk(installed) != key[2]:
                raise Refused('Installed version changed')
            self.verified = key
        return key[2], self.prefs()

    def ready(self):
        sdk = int(self.adb('shell', 'getprop', 'ro.build.version.sdk'))
        if sdk < 21:
            return False
        if sdk < 23:
            return True
        state = self.adb('shell', 'dumpsys', 'package', PACKAGE)
        location = re.search(r'android.permission.ACCESS_(?:FINE|COARSE)_LOCATION: granted=true', state)
        settings = self.adb('shell', 'appops', 'get', PACKAGE, 'WRITE_SETTINGS')
        return bool(location and re.search(r'WRITE_SETTINGS:\s*allow\b', settings))

    def check_artifact(self, path):
        if digest(path.read_bytes()) != self.digest or read_apk(path) != self.target:
            raise Refused('Release verification failed')

    def install(self, path, folder):
        self.check_artifact(path)
        self.verified = None
        version, playlist = self.inspect(folder)
        if not 0 < version < self.target:
            raise Refused('A newer version is required')
        if not self.ready():
            raise Refused('Required player permissions need review')
        # Only Android's atomic replacement. Never clear, uninstall or allow downgrades.
        result = self.adb('install', '-r', str(path), timeout=180)
        if 'Success' not in result.splitlines():
            raise Refused('Android rejected the update')
        self.adb('shell', 'am', 'start', '-W', '-n', PACKAGE + '/.ui.player.PlayerActivity')
        for _ in range(12):
            new_version, current = self.inspect(folder)
            active = self.adb('shell', 'dumpsys', 'activity', 'activities')
            if new_version == self.target and current == playlist and re.search(r'(?:mResumedActivity|topResumedActivity|ResumedActivity)\s*[:=].*com\.signagex\.ai/', active):
                return
            time.sleep(2)
        raise Refused('Installed; playback or saved playlist needs review')


def persist(path, value):
    tmp = path.with_suffix('.tmp')
    tmp.write_text(json.dumps(value))
    os.replace(tmp, path)


def serve(args):
    token = args.token.read_text().strip()
    if not re.fullmatch('[a-f0-9]{64}', token):
        raise Refused('Invalid enrollment token')
    device = Device(args.serial, args.code)
    folder = args.state
    folder.mkdir(mode=0o700, parents=True, exist_ok=True)
    lock = (folder / 'lock').open('a')
    fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
    journal = folder / 'job.json'
    while True:
        try:
            version, eligible = 0, False
            try:
                version, _ = device.inspect(folder)
                eligible = 0 < version < device.target and device.ready()
            except (Refused, OSError, ValueError, subprocess.SubprocessError, ET.ParseError):
                pass
            result = json.loads(journal.read_text()) if journal.exists() else None
            body = json.dumps(dict(playerCode=args.code, installedCode=version, eligible=eligible, result=result))
            # Provide the per-device token through stdin, never in process arguments.
            reply = subprocess.run(['curl','--silent','--show-error','--fail','--max-time','15','--config','-','-H','Content-Type: application/json','--data-binary',body,API],
                input='header = "x-installer-token: '+token+'"\n', text=True, capture_output=True, check=True)
            job = json.loads(reply.stdout).get('job')
            if result:
                journal.unlink()
            if job:
                state = dict(id=job['id'],phase='needs_review',detail='Installer interrupted; verify the player')
                persist(journal,state)
                if eligible and job['code']==device.target and job['digest']==device.digest:
                    try:
                        with tempfile.TemporaryDirectory(dir=folder) as tmp:
                            apk = Path(tmp) / 'release.apk'
                            run('curl','-fsSL','--proto','=https','--proto-redir','=https','--max-time','120',device.url,'-o',str(apk),timeout=125)
                            device.install(apk,folder)
                        state.update(phase='updated',detail='Installed version, pairing, playlist and foreground player verified')
                    except (Refused, OSError, ValueError, subprocess.SubprocessError, ET.ParseError) as exc:
                        state.update(phase='needs_review',detail=str(exc) if isinstance(exc,Refused) else 'Check device connectivity and package state')
                persist(journal,state)
        except (OSError, ValueError, subprocess.SubprocessError):
            pass  # Network loss does not replay an install. Retry the durable result.
        time.sleep(20)


if __name__ == '__main__':
    os.umask(0o077)
    parser=argparse.ArgumentParser()
    parser.add_argument('--serial',required=True)
    parser.add_argument('--code',required=True)
    parser.add_argument('--token',required=True,type=Path)
    parser.add_argument('--state',required=True,type=Path)
    serve(parser.parse_args())
