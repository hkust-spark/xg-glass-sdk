from __future__ import annotations

import pytest

from xg_glass_cli.video import _is_bilibili_url, _is_youtube_url


@pytest.mark.parametrize("url", ["https://www.bilibili.com/video/BV1", "https://b23.tv/x", "bilibili.com/video/BV1"])
def test_bilibili_urls(url) -> None:
    assert _is_bilibili_url(url)


@pytest.mark.parametrize("url", ["https://www.youtube.com/watch?v=1", "https://youtu.be/1", "m.youtube.com/watch?v=1"])
def test_youtube_urls(url) -> None:
    assert _is_youtube_url(url)


@pytest.mark.parametrize("url", ["https://evil.example/?x=bilibili.com", "https://notbilibili.com/", "https://youtube.com.evil.example/"])
def test_other_hosts_are_not_matched(url) -> None:
    assert not _is_bilibili_url(url)
    assert not _is_youtube_url(url)
