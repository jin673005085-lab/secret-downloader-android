"""Shared X post reader, also bundled as a private yt-dlp plugin in the APK.

Keep this file independent of the rest of vidl. Only the normalized attachments
cross the Android process boundary, never the raw user, cookies or quoted post.
"""
import json
import time
from urllib.parse import urlsplit

from yt_dlp.extractor.twitter import TwitterIE
from yt_dlp.utils import ExtractorError


def is_gif_url(url):
    return urlsplit(url).path.lower().startswith('/tweet_video/')


def is_video_url(url):
    try:
        parts = urlsplit(url)
        return (parts.scheme == 'https' and parts.hostname == 'video.twimg.com'
                and parts.username is None and parts.port in (None, 443)
                and parts.path.lower().endswith(('.mp4', '.m3u8')))
    except ValueError:
        return False


def _own_media(status):
    # Syndication's synthesized extended_entities includes the quoted post.
    if 'mediaDetails' in status:
        return status.get('mediaDetails') or []
    if status.get('quoted_tweet'):
        return []
    media = (status.get('extended_entities') or {}).get('media')
    if media:
        return media
    video = status.get('video')
    if isinstance(video, dict) and video.get('variants'):
        return [{'type': 'video', 'media_url_https': video.get('poster'), 'video_info': video}]
    bindings = (status.get('card') or {}).get('binding_values') or {}
    if isinstance(bindings, dict):
        card = (bindings.get('unified_card') or {}).get('string_value')
        if isinstance(card, str):
            try:
                entities = json.loads(card).get('media_entities')
                if isinstance(entities, dict) and entities:
                    return list(entities.values())
            except (ValueError, AttributeError):
                pass
    return (status.get('entities') or {}).get('media') or []


def _variant(value):
    if isinstance(value, str):
        value = {'url': value}
    if not isinstance(value, dict):
        return None
    link = value.get('url') or value.get('src')
    if not isinstance(link, str) or not is_video_url(link):
        return None
    try:
        bitrate = max(0, int(value.get('bitrate') or value.get('bit_rate') or 0))
    except (ValueError, TypeError, OverflowError):
        bitrate = 0
    return {'url': link, 'bitrate': bitrate}


def _poster(value):
    if isinstance(value, str):
        try:
            parts = urlsplit(value)
            if (parts.scheme in ('http', 'https') and parts.hostname == 'pbs.twimg.com'
                    and parts.port in (None, 80, 443) and parts.username is None):
                return value
        except ValueError:
            pass
    return ''


def normalize_media(status):
    results = []
    for raw in _own_media(status):
        item = raw if isinstance(raw, dict) else {}
        info = item.get('video_info')
        if not isinstance(info, dict):
            info = {}
        sources = info.get('variants') or item.get('variants')
        variants = [v for v in map(_variant, sources) if v] if isinstance(sources, list) else []
        picture = _poster(item.get('media_url_https') or item.get('media_url'))
        duration = info.get('duration_millis')
        if not isinstance(duration, (int, float)) or duration < 0:
            duration = 0
        kind = item.get('type')
        if any(is_gif_url(v['url']) for v in variants) or kind in ('gif', 'animated_gif'):
            kind = 'animated_gif'
        elif variants:
            kind = 'video'
        # Keep positions stable even if another attachment has an unknown type.
        results.append({
            'type': kind, 'media_url_https': picture,
            'id_str': str(item.get('id_str') or item.get('id') or ''),
            'video_info': {'variants': variants, 'duration_millis': duration},
        })
    return results


def read_post(extractor, twid):
    for attempt in range(2):
        try:
            status = extractor._extract_status(twid) or {}
            media = normalize_media(status)
            if media or status.get('id_str') or status.get('full_text') or attempt:
                user = status.get('user') or {}
                return {
                    'id': twid, 'mediaDetails': media,
                    'title': status.get('full_text') or status.get('text') or f'推文 {twid}',
                    'author': user.get('name') or user.get('screen_name') or '',
                }
        except ExtractorError as error:
            code = getattr(error.cause, 'status', None)
            if attempt or (error.expected and error.cause is None) or (code and 400 <= code < 500 and code != 408):
                raise
        extractor.report_warning('X 暂未返回完整数据，正在重试一次')
        time.sleep(0.5)


class SecretXIE(TwitterIE):
    """Private metadata-only protocol for the Android preview and transfer queue."""

    IE_NAME = 'secret-x'
    _VALID_URL = r'secret-x:(?P<id>[0-9]+)$'

    def _real_extract(self, url):
        twid = self._match_id(url)
        post = read_post(self, twid)
        return self.playlist_result([], twid, 'X', mediaDetails=post['mediaDetails'])
