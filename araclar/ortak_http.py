"""Ortak HTTP/olcum yardimcilari (kalici arac)."""
import ssl, re
import requests
from requests.adapters import HTTPAdapter

requests.packages.urllib3.disable_warnings()

UA_CHROME = ('Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 '
             '(KHTML, like Gecko) Chrome/157.0.0.0 Safari/537.36')
UA_BOT = 'Mozilla/5.0 (compatible; Googlebot/2.1; +http://www.google.com/bot.html)'


def sess(retries=1):
    s = requests.Session()
    s.mount('https://', HTTPAdapter(max_retries=retries))
    s.verify = False
    s.headers.update({
        'User-Agent': UA_CHROME,
        'Accept': 'text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8',
        'Accept-Language': 'tr-TR,tr;q=0.9,en;q=0.8',
    })
    return s


def get(s, url, referer=None, ua=None, timeout=25, stream=False, headers=None):
    h = {}
    if referer:
        h['Referer'] = referer
    if ua:
        h['User-Agent'] = ua
    if headers:
        h.update(headers)
    try:
        return s.get(url, headers=h, timeout=timeout, allow_redirects=True, stream=stream)
    except Exception as e:
        return e


def video_kind(b):
    """Gercek video bayti mi? (MPEG-TS / MP4 / fMP4 / MKV)"""
    if not b or len(b) < 16:
        return None, 'cok kisa'
    if b[4:8] == b'ftyp':
        return 'MP4', 'ftyp'
    if len(b) >= 188 and b[0] == 0x47 and len(b) % 188 == 0:
        return 'MPEG-TS', 'TS 188x%d' % (len(b) // 188)
    if b[0] == 0x47:
        return 'MPEG-TS', 'TS 0x47 (kismi)'
    if b[:4] == b'\x1a\x45\xdf\xa3':
        return 'MKV', 'EBML'
    if b'moof' in b[:4096] and b'mdat' in b[:200000]:
        return 'fMP4', 'moof+mdat'
    if b'#EXTM3U' in b[:2000]:
        return 'HLS', 'm3u8'
    return None, 'video degil (ilk8=%s)' % b[:8].hex(' ')


def sniff_challenge(text):
    t = text.lower()
    if 'just a moment' in t or 'cf_chl_opt' in t:
        return 'CF-CHALLENGE'
    if 'you have been blocked' in t or 'attention required' in t:
        return 'CF-BLOCK'
    return None
