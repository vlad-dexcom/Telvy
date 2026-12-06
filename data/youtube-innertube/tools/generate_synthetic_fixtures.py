"""Generates the synthetic innertube fixtures from documented TVHTML5 response shapes (no real account data).

Usage: python3 tools/generate_synthetic_fixtures.py src/jvmCommonTest/resources/fixtures
Replaced by `./gradlew :data:youtube-innertube:recordFixtures` once a dedicated test account records real ones.
"""
import gzip, json, os, shutil, sys, urllib.parse

ROOT = sys.argv[1]
CH1, CH2, CH3 = "UCx1Synthetic0Channel001", "UCx1Synthetic0Channel002", "UCx1Synthetic0Channel003"
PRIV, PUB = "PLsyntheticPrivate01", "PLsyntheticPublic001"
RC = {"responseContext": {"visitorData": "SCRUBBED", "serviceTrackingParams": [
    {"service": "GFEEDBACK", "params": [{"key": "visitor_data", "value": "SCRUBBED"}]}]}}

def v(n): return "synthVid%03d" % n
def thumbs(vid=None, url=None):
    u = url or "https://i.ytimg.com/vi/%s/hqdefault.jpg" % vid
    return {"thumbnails": [{"url": u, "width": 480, "height": 360}]}
def text(s): return {"simpleText": s}

def video_tile(n, title, channel=CH1, channel_name="Synthetic Channel One", duration="3:33", resume=None,
               start=None, live=False, thumb=None, channel_in_menu=False, views="1,234 views", line2=None):
    overlays = [{"thumbnailOverlayTimeStatusRenderer": {"text": text("LIVE" if live else duration),
                                                         "style": "LIVE" if live else "DEFAULT"}}]
    if resume is not None:
        overlays.append({"thumbnailOverlayResumePlaybackRenderer": {"percentDurationWatched": resume}})
    watch = {"videoId": v(n)}
    if start is not None:
        watch["startTimeSeconds"] = start
    line1 = {"lineItemRenderer": {"text": {"runs": [{"text": channel_name}]}}}
    if channel and not channel_in_menu:
        line1["lineItemRenderer"]["text"]["runs"][0]["navigationEndpoint"] = {"browseEndpoint": {"browseId": channel}}
    tile = {"style": "TILE_STYLE_YTLR_DEFAULT", "contentId": v(n), "contentType": "TILE_CONTENT_TYPE_VIDEO",
            "header": {"tileHeaderRenderer": {"thumbnail": thumb or thumbs(v(n)), "thumbnailOverlays": overlays}},
            "metadata": {"tileMetadataRenderer": {"title": text(title), "lines": [
                {"lineRenderer": {"items": [line1]}},
                {"lineRenderer": {"items": line2 or [{"lineItemRenderer": {"text": text(views)}},
                                                     {"lineItemRenderer": {"text": text("2 days ago")}}]}}]}},
            "onSelectCommand": {"clickTrackingParams": "SCRUBBED", "watchEndpoint": watch},
            "trackingParams": "SCRUBBED"}
    if channel and channel_in_menu:
        tile["menu"] = {"menuRenderer": {"items": [{"menuNavigationItemRenderer": {
            "text": text("Go to channel"), "navigationEndpoint": {"browseEndpoint": {"browseId": channel}}}}]}}
    return {"tileRenderer": tile}

def feedback_item(token, icon=None, hide=True, label="Remove from watch history"):
    """A menu entry with a feedback token (continue-watching §3.2). The real TV FEhistory entry has no icon."""
    fe = {"feedbackToken": token, "actions": [{"clickTrackingParams": "SCRUBBED", "openPopupAction": {"popup": {
        "overlayMessageRenderer": {"title": {"runs": [{"text": "Removed from watch history"}]}}}, "popupType": "TOAST"}}]}
    if hide:
        fe["uiActions"] = {"hideEnclosingContainer": True}
    item = {"text": {"runs": [{"text": label}]},
            "serviceEndpoint": {"clickTrackingParams": "SCRUBBED", "feedbackEndpoint": fe}, "trackingParams": "SCRUBBED"}
    if icon:
        item["icon"] = {"iconType": icon}
    return {"menuServiceItemRenderer": item}

def watch_later_item(n):
    return {"menuServiceItemRenderer": {"text": {"runs": [{"text": "Save to Watch later"}]}, "serviceEndpoint": {
        "clickTrackingParams": "SCRUBBED", "playlistEditEndpoint": {"playlistId": "WL", "actions": [
            {"addedVideoId": v(n), "action": "ACTION_ADD_VIDEO"}]}}, "trackingParams": "SCRUBBED"}}

def with_menu(t, items):
    """The SmartTube-documented `menu` shape."""
    t["tileRenderer"]["menu"] = {"menuRenderer": {"items": items}}
    return t

def with_long_press(t, items):
    """The shape of the real TV FEhistory (2026): the menu of `onLongPressCommand`."""
    t["tileRenderer"]["onLongPressCommand"] = {"clickTrackingParams": "SCRUBBED",
                                               "showMenuCommand": {"menu": {"menuRenderer": {"items": items}}}}
    return t

def history_tile(n, title, **kw):
    """A real-shaped history tile: watch entry, remove-from-history (no icon), Watch later."""
    return with_long_press(video_tile(n, title, **kw), [
        {"menuNavigationItemRenderer": {"text": text("Play"), "navigationEndpoint": {"watchEndpoint": {"videoId": v(n)}}}},
        feedback_item("synthFeedback%03dReal" % n), watch_later_item(n)])

def playlist_tile(pid, title, count):
    return {"tileRenderer": {"contentId": pid, "contentType": "TILE_CONTENT_TYPE_PLAYLIST",
        "header": {"tileHeaderRenderer": {"thumbnail": thumbs(url="https://i.ytimg.com/vi/%s/hqdefault.jpg" % v(1)),
            "thumbnailOverlays": [{"thumbnailOverlayBottomPanelRenderer": {"text": text("%d videos" % count)}}]}},
        "metadata": {"tileMetadataRenderer": {"title": text(title)}},
        "onSelectCommand": {"browseEndpoint": {"browseId": "VL" + pid}}, "trackingParams": "SCRUBBED"}}

def channel_tile(cid, name, avatar="//yt3.ggpht.com/synthetic-avatar=s176"):
    return {"tileRenderer": {"contentId": cid, "contentType": "TILE_CONTENT_TYPE_CHANNEL",
        "header": {"tileHeaderRenderer": {"thumbnail": {"thumbnails": [{"url": avatar, "width": 176, "height": 176}]}}},
        "metadata": {"tileMetadataRenderer": {"title": text(name)}},
        "onSelectCommand": {"browseEndpoint": {"browseId": cid}}, "trackingParams": "SCRUBBED"}}

def cont(token): return [{"nextContinuationData": {"continuation": token, "clickTrackingParams": "SCRUBBED"}}]

def shelf(title, items, token=None):
    hl = {"items": items}
    if token: hl["continuations"] = cont(token)
    s = {"content": {"horizontalListRenderer": hl}, "trackingParams": "SCRUBBED"}
    if title is not None:
        s["headerRenderer"] = {"shelfHeaderRenderer": {"title": text(title)}}
    return {"shelfRenderer": s}

def browse(content):
    return dict(RC, contents={"tvBrowseRenderer": {"content": {"tvSurfaceContentRenderer": {"content": content}}}})

def continuation(key, value): return dict(RC, continuationContents={key: value})

def ex(endpoint, key, body, status=200, method="POST"):
    return {"method": method, "url": "https://www.youtube.com/youtubei/v1/" + endpoint, "endpoint": endpoint,
            "key": key, "requestBodySha256": None, "status": status, "body": json.dumps(body, ensure_ascii=False)}

S = {}
S["subscriptions"] = [
    ex("browse", "FEsubscriptions", browse({"sectionListRenderer": {"contents": [
        shelf("Today", [history_tile(1, "Synthetic video one"), video_tile(2, "Synthetic video two", duration="1:02:03")],
              "4qmFsgSyntheticShelfToday"),
        shelf("Yesterday", [
            video_tile(3, "Synthetic video three", channel=CH2, channel_name="Synthetic Channel Two", channel_in_menu=True,
                       thumb={"thumbnails": [{"url": "//i.ytimg.com/vi/synthVid003/mq.jpg", "width": 320, "height": 180},
                                             {"url": "http://i.ytimg.com/vi/synthVid003/insecure.jpg", "width": 1, "height": 1}]}),
            {"tileRenderer": {"contentId": "bad-id", "contentType": "TILE_CONTENT_TYPE_VIDEO",
                              "metadata": {"tileMetadataRenderer": {"title": text("Invalid ID tile")}}}},
            video_tile(9, "Synthetic video without channel", channel=None),
            {"pivotUnknownRenderer": {"title": text("Unknown renderer")}},
            video_tile(10, "Synthetic live stream", live=True),
        ])], "continuations": cont("4qmFsgSyntheticSubsPage2")}})),
    ex("browse", "4qmFsgSyntheticSubsPage2", continuation("sectionListContinuation", {
        "contents": [shelf("Earlier", [video_tile(4, "Synthetic video four")])],
        "continuations": cont("4qmFsgSyntheticSubsPage3")})),
    ex("browse", "4qmFsgSyntheticSubsPage3", continuation("sectionListContinuation", {
        "contents": [shelf("Last week", [video_tile(5, "Synthetic video five")])]})),
]
S["recommendations"] = [
    ex("browse", "default", browse({"sectionListRenderer": {"contents": [
        shelf(None, [video_tile(1, "Synthetic video one"), video_tile(2, "Synthetic video two")], "4qmFsgSyntheticRecShelf"),
        shelf("Synthetic playlists", [playlist_tile(PUB, "Synthetic public playlist", 12)]),
        shelf("Synthetic channels", [channel_tile(CH2, "Synthetic Channel Two")]),
        shelf("Empty shelf", []),
    ], "continuations": cont("4qmFsgSyntheticRecPage2")}})),
    ex("browse", "4qmFsgSyntheticRecShelf", continuation("horizontalListContinuation", {
        "items": [video_tile(6, "Synthetic video six"), video_tile(7, "Synthetic video seven")]})),
]
S["history"] = [
    ex("browse", "FEhistory", browse({"gridRenderer": {"items": [
        video_tile(1, "Synthetic video one", resume=45, start=96),
        video_tile(2, "Synthetic video two", resume=150),
        video_tile(3, "Synthetic video three"),
        video_tile(4, "Synthetic video four", resume=-5),
        # continue-watching §3.2 / AC-1: where the remove-from-history token is and when it is accepted.
        with_long_press(with_menu(video_tile(11, "Synthetic history eleven", resume=40),
                                  [feedback_item("synthFeedback011Menu", icon="DELETE")]),
                        [feedback_item("synthFeedback011Menu", icon="DELETE")]),
        with_long_press(video_tile(12, "Synthetic history twelve"),
                        [feedback_item("synthFeedback012Press", icon="REMOVE")]),
        history_tile(13, "Synthetic history thirteen", resume=30),
        with_long_press(with_menu(video_tile(14, "Synthetic history fourteen"),
                                  [feedback_item("synthFeedback014First", icon="DELETE")]),
                        [feedback_item("synthFeedback014Second")]),
        with_long_press(video_tile(15, "Synthetic history fifteen"),
                        [feedback_item("synthFeedback015NotInterested", icon="NOT_INTERESTED", label="Not interested")]),
        with_long_press(video_tile(16, "Synthetic history sixteen"), [feedback_item("synthFeedback016/bad token")]),
        with_long_press(video_tile(17, "Synthetic history seventeen"),
                        [feedback_item("synthFeedback017NoHide", hide=False), watch_later_item(17)]),
    ], "continuations": cont("4qmFsgSyntheticHistoryPage2")}})),
]
S["history-continuation"] = [
    ex("browse", "4qmFsgSyntheticHistoryPage2", continuation("gridContinuation", {"items": [
        history_tile(18, "Synthetic history eighteen", resume=20)]})),
]
S["history-remove"] = [ex("feedback", "", dict(RC, feedbackResponses=[{"isProcessed": True}]))]
S["history-remove-unprocessed"] = [ex("feedback", "", dict(RC, feedbackResponses=[{"isProcessed": False}]))]
S["history-remove-error"] = [ex("feedback", "", {"error": {"code": 400, "message": "Request contains an invalid argument.",
                                                           "status": "INVALID_ARGUMENT"}})]
S["channels"] = [
    ex("browse", "FEchannels", browse({"gridRenderer": {"items": [
        channel_tile(CH1, "Synthetic Channel One", avatar="https://yt3.ggpht.com/synthetic-one=s176"),
        channel_tile(CH2, "Synthetic Channel Two"),
        channel_tile("UCtooShort", "Invalid channel"),
    ]}})),
]
S["playlists"] = [
    ex("browse", "FEplaylist_aggregation", browse({"gridRenderer": {"items": [
        playlist_tile("WL", "Watch later", 2), playlist_tile("LL", "Liked videos", 1),
        playlist_tile(PRIV, "Synthetic private playlist", 4), playlist_tile(PUB, "Synthetic public playlist", 12),
    ]}})),
]
def plist(pid, items, token=None):
    pl = {"contents": items}
    if token: pl["continuations"] = cont(token)
    return browse({"twoColumnRenderer": {"rightColumn": {"playlistVideoListRenderer": pl}}})
S["playlist-private"] = [
    ex("browse", "VL" + PRIV, plist(PRIV, [video_tile(1, "Synthetic video one"), video_tile(2, "Synthetic video two")],
                                      "4qmFsgSyntheticPrivPage2")),
    ex("browse", "4qmFsgSyntheticPrivPage2", dict(RC, onResponseReceivedActions=[{"appendContinuationItemsAction": {
        "continuationItems": [video_tile(3, "Synthetic video three"), video_tile(4, "Synthetic video four")]}}])),
]
S["playlist-wl"] = [ex("browse", "VLWL", plist("WL", [history_tile(1, "Synthetic video one", resume=30), video_tile(5, "Synthetic video five")]))]
S["playlist-ll"] = [ex("browse", "VLLL", plist("LL", [video_tile(2, "Synthetic video two")]))]
S["save-targets"] = [ex("playlist/get_add_to_playlist", v(1), dict(RC, contents=[{"addToPlaylistRenderer": {"playlists": [
    {"playlistAddToOptionRenderer": {"playlistId": "WL", "title": text("Watch later"), "containsSelectedVideos": "ALL", "privacy": "PRIVATE"}},
    {"playlistAddToOptionRenderer": {"playlistId": PRIV, "title": text("Synthetic private playlist"), "containsSelectedVideos": "ALL", "privacy": "PRIVATE"}},
    {"playlistAddToOptionRenderer": {"playlistId": PUB, "title": text("Synthetic public playlist"), "containsSelectedVideos": "NONE", "privacy": "PUBLIC"}},
    {"playlistAddToOptionRenderer": {"playlistId": "!", "title": text("Invalid"), "containsSelectedVideos": "NONE"}},
]}}]))]

def next_body(n, like, channel=CH1, subscribed=True, wl=None, resume=None):
    meta = {"videoId": v(n), "title": text("Synthetic video %d" % n),
            "likeButton": {"likeButtonRenderer": {"likeStatus": like, "trackingParams": "SCRUBBED"}}}
    if channel:
        meta["owner"] = {"videoOwnerRenderer": {"title": {"runs": [{"text": "Synthetic Channel One"}]},
            "navigationEndpoint": {"browseEndpoint": {"browseId": channel}},
            "subscribeButton": {"subscribeButtonRenderer": {"subscribed": subscribed, "channelId": channel}}}}
    contents = [{"itemSectionRenderer": {"contents": [{"videoMetadataRenderer": meta}]}}]
    if wl is not None:
        contents.append({"buttonsRenderer": {"buttons": [{"toggleButtonRenderer": {"isToggled": wl,
            "defaultServiceEndpoint": {"playlistEditEndpoint": {"playlistId": "WL", "actions": [{"action": "ACTION_ADD_VIDEO", "addedVideoId": v(n)}]}},
            "toggledServiceEndpoint": {"playlistEditEndpoint": {"playlistId": "WL", "actions": [{"action": "ACTION_REMOVE_VIDEO_BY_VIDEO_ID", "removedVideoId": v(n)}]}}}}]}})
    if resume is not None:
        contents.append({"thumbnailOverlays": [{"thumbnailOverlayResumePlaybackRenderer": {"percentDurationWatched": resume}}]})
    related = [{"shelfRenderer": {"content": {"horizontalListRenderer": {"items": [
        video_tile(8, "Synthetic related video", resume=99)]}}}}]
    return dict(RC, contents={"singleColumnWatchNextResults": {"results": {"results": {"contents": contents}},
                                                               "pivot": {"sectionListRenderer": {"contents": related}}}})
S["video-state"] = [
    ex("next", v(1), next_body(1, "LIKE", subscribed=True, wl=True, resume=30)),
    ex("next", v(2), next_body(2, "DISLIKE", subscribed=False)),
    ex("next", v(3), next_body(3, "INDIFFERENT", channel=None)),
]
S["watch-later"] = [
    ex("browse/edit_playlist", "WL/ACTION_ADD_VIDEO/" + v(1), dict(RC, status="STATUS_SUCCEEDED", playlistEditResults=[{}])),
    ex("next", v(1), next_body(1, "INDIFFERENT", wl=True)),
    ex("browse/edit_playlist", "WL/ACTION_REMOVE_VIDEO_BY_VIDEO_ID/" + v(1), dict(RC, status="STATUS_SUCCEEDED")),
    ex("next", v(1), next_body(1, "INDIFFERENT", wl=False)),
]
S["actions"] = [
    ex("like/like", v(1), dict(RC)),
    ex("like/dislike", v(1), dict(RC)),
    ex("like/removelike", v(1), dict(RC)),
    ex("subscription/subscribe", CH2, dict(RC, actions=[{"updateSubscribeButtonAction": {"subscribed": True, "channelId": CH2}}])),
    ex("subscription/unsubscribe", CH2, dict(RC, actions=[{"updateSubscribeButtonAction": {"subscribed": False, "channelId": CH2}}])),
    ex("browse/edit_playlist", PUB + "/ACTION_ADD_VIDEO/" + v(1), dict(RC, status="STATUS_SUCCEEDED")),
    ex("browse/edit_playlist", PUB + "/ACTION_REMOVE_VIDEO_BY_VIDEO_ID/" + v(1), dict(RC, status="STATUS_FAILED")),
]
TRACK = "https://s.youtube.com/api/stats/%s?cl=700000000&docid=synthVid001&ei=SCRUBBED&fexp=&ns=yt&plid=SCRUBBED&el=leanback&len=213&of=SCRUBBED&vm=SCRUBBED"
S["player"] = [ex("player", v(1), dict(RC, playabilityStatus={"status": "OK"},
    videoDetails={"videoId": v(1), "lengthSeconds": "213", "title": "Synthetic video one"},
    playbackTracking={"videostatsPlaybackUrl": {"baseUrl": TRACK % "playback"},
                      "videostatsWatchtimeUrl": {"baseUrl": TRACK % "watchtime"},
                      "ptrackingUrl": {"baseUrl": "https://www.youtube.com/ptracking?ei=SCRUBBED"}},
    streamingData={"expiresInSeconds": "21540", "adaptiveFormats": []}))]
S["player-no-tracking"] = [ex("player", v(2), dict(RC, playabilityStatus={"status": "OK"},
    videoDetails={"videoId": v(2), "lengthSeconds": "60"}))]
S["player-bot-check"] = [ex("player", v(3), dict(RC, playabilityStatus={"status": "LOGIN_REQUIRED",
    "reason": "Sign in to confirm you\u2019re not a bot"}))]


# ---- signed-in-streams §3.5: age-gated player responses (synthetic; URLs carry no real signatures or IPs).
AG = "synthAge001"
GV = "https://rr1---sn-synthetic.googlevideo.com/videoplayback?expire=1800021600&itag=%d&source=youtube&n=synthN%d&sig=SYNTHSIG"
def ag_details(vid=AG, title="Synthetic age-gated video"):
    d = {"videoId": vid, "lengthSeconds": "5400", "channelId": CH1, "author": "Synthetic Channel One",
         "viewCount": "12345", "shortDescription": "Synthetic description\nline two", "isLiveContent": False,
         "keywords": ["synthetic", "age"], "thumbnail": thumbs(vid)}
    if title is not None:
        d["title"] = title
    return d
def fmt(itag, mime, cipher=False, url=None, **kw):
    u = url or GV % (itag, itag)
    f = dict({"itag": itag, "mimeType": mime, "bitrate": 1000 * itag, "lastModified": "1700000000000000",
              "contentLength": str(100000 * itag), "approxDurationMs": "5400000"}, **kw)
    if cipher:
        base = u.replace("&sig=SYNTHSIG", "")
        f["signatureCipher"] = "s=SYNTHS%d&sp=sig&url=%s" % (itag, urllib.parse.quote(base, safe=""))
    else:
        f["url"] = u
    return f
def rng(a, b): return {"start": str(a), "end": str(b)}
def ag_formats(cipher=False):
    return {"expiresInSeconds": "21540",
        "formats": [fmt(18, 'video/mp4; codecs="avc1.42001E, mp4a.40.2"', cipher, width=640, height=360, fps=30)],
        "adaptiveFormats": [
            fmt(137, 'video/mp4; codecs="avc1.640028"', cipher, width=1920, height=1080, fps=30,
                initRange=rng(0, 740), indexRange=rng(741, 1500)),
            fmt(248, 'video/webm; codecs="vp9"', cipher, width=1920, height=1080, fps=30,
                initRange=rng(0, 219), indexRange=rng(220, 900)),
            fmt(337, 'video/webm; codecs="vp09.02.51.10.01.09.16.09.00"', cipher, width=3840, height=2160, fps=60,
                colorInfo={"primaries": "COLOR_PRIMARIES_BT2020",
                           "transferCharacteristics": "COLOR_TRANSFER_CHARACTERISTICS_SMPTEST2084"}),
            fmt(136, 'video/mp4; codecs="avc1.4d401f"', cipher, width=1280, height=720, fps=60,
                initRange=rng(0, 739), indexRange=rng(740, 1400)),
            fmt(140, 'audio/mp4; codecs="mp4a.40.2"', cipher, audioQuality="AUDIO_QUALITY_MEDIUM",
                initRange=rng(0, 631), indexRange=rng(632, 1200), averageBitrate=129000,
                audioTrack={"displayName": "English original", "id": "en.4", "audioIsDefault": True},
                url=None if cipher else (GV % (140, 140)) + "&xtags=acont%3Doriginal%3Alang%3Den"),
            fmt(251, 'audio/webm; codecs="opus"', cipher, audioQuality="AUDIO_QUALITY_MEDIUM",
                initRange=rng(0, 265), indexRange=rng(266, 900),
                audioTrack={"displayName": "Deutsch", "id": "de.3", "audioIsDefault": False},
                url=None if cipher else (GV % (251, 251)) + "&xtags=acont%3Ddubbed%3Alang%3Dde"),
            fmt(399, 'video/mp4; codecs="av01.0.08M.08"', cipher, width=1920, height=1080, fps=30,
                type="FORMAT_STREAM_TYPE_OTF"),
        ]}
def ag_player(status="OK", sd=None, details=True, reason=None, **extra):
    ps = {"status": status}
    if reason:
        ps["reason"] = reason
    body = dict(RC, playabilityStatus=ps, **extra)
    if details:
        body["videoDetails"] = ag_details() if details is True else details
    if sd is not None:
        body["streamingData"] = sd
    return body
# The shape YouTube actually returns to the signed-in TV player (2026-12-06, emulator): videoDetails without title,
# author, viewCount, shortDescription or keywords; those come from the TV `next` response.
AG_TV_DETAILS = {"videoId": AG, "lengthSeconds": "5400", "channelId": CH1, "isOwnerViewing": False,
                 "isCrawlable": True, "thumbnail": thumbs(AG), "allowRatings": True, "isPrivate": False,
                 "isLiveContent": False}
AG_NEXT = dict(RC, contents={"singleColumnWatchNextResults": {"results": {"results": {"contents": [
    {"itemSectionRenderer": {"contents": [{"videoMetadataRenderer": {
        "videoId": AG, "title": {"runs": [{"text": "Synthetic age-gated video"}]},
        "viewCount": {"videoViewCountRenderer": {"viewCount": text("12,345 views")}},
        "owner": {"videoOwnerRenderer": {"title": {"runs": [{"text": "Synthetic Channel One"}]},
                  "navigationEndpoint": {"browseEndpoint": {"browseId": CH1}}}}}}]}}]}}}})
S["age-gated-tv-shape"] = [ex("player", AG, ag_player(sd=ag_formats(), details=AG_TV_DETAILS)), ex("next", AG, AG_NEXT)]
S["age-gated-ok-url"] = [ex("player", AG, ag_player(sd=ag_formats()))]
S["age-gated-ok-cipher"] = [ex("player", AG, ag_player(sd=ag_formats(cipher=True)))]
S["age-gated-sabr-only"] = [ex("player", AG, ag_player(sd={"expiresInSeconds": "21540",
    "serverAbrStreamingUrl": "https://rr1---sn-synthetic.googlevideo.com/videoplayback?sabr=1&n=synthN0",
    "adaptiveFormats": [{"itag": 137, "mimeType": 'video/mp4; codecs="avc1.640028"', "width": 1920, "height": 1080}]}))]
S["age-gated-verify"] = [ex("player", AG, ag_player(status="LOGIN_REQUIRED", details=False,
    reason="Sign in to confirm your age"))]
S["age-gated-bot-check"] = [ex("player", AG, ag_player(status="LOGIN_REQUIRED", details=False,
    reason="Sign in to confirm you\u2019re not a bot"))]
S["age-gated-foreign-host"] = [ex("player", AG, ag_player(sd={"expiresInSeconds": "21540", "adaptiveFormats": [
    fmt(137, 'video/mp4; codecs="avc1.640028"', width=1920, height=1080, fps=30,
        url="https://evil.example.com/videoplayback?itag=137&n=synthN137"),
    fmt(136, 'video/mp4; codecs="avc1.4d401f"', width=1280, height=720, fps=30,
        url="http://rr1---sn-synthetic.googlevideo.com/videoplayback?itag=136&n=synthN136"),
    fmt(135, 'video/mp4; codecs="avc1.4d401e"', width=854, height=480, fps=30,
        url="https://rr1---sn-synthetic.googlevideo.com.evil.example/videoplayback?itag=135"),
    fmt(140, 'audio/mp4; codecs="mp4a.40.2"'),
]}))]


# ---- home-personalized: shapes of the 2025 TV home (§1.1), all synthetic.
CH4 = "UCx1Synthetic0Channel004"

def home_video(n, title, channel=CH3, channel_name="Synthetic Channel Three", **kw):
    """2025 recommended tile: plain channel run, channel ID only in onLongPressCommand."""
    t = video_tile(n, title, channel=None, channel_name=channel_name, **kw)
    t["tileRenderer"]["onLongPressCommand"] = {"showMenuCommand": {"menu": {"menuRenderer": {"items": [
        {"menuServiceItemRenderer": {"text": text("Not interested"), "trackingParams": "SCRUBBED"}},
        feedback_item("synthFeedbackHome%03d" % n, label="Remove"),
        {"menuNavigationItemRenderer": {"text": text("Go to channel"),
                                        "navigationEndpoint": {"browseEndpoint": {"browseId": channel}}}}]}}}}
    return t

def shorts_tile(n, title):
    return {"tileRenderer": {"contentId": v(n), "contentType": "TILE_CONTENT_TYPE_SHORTS",
        "header": {"tileHeaderRenderer": {"thumbnail": thumbs(v(n))}},
        "metadata": {"tileMetadataRenderer": {"title": text(title)}},
        "onSelectCommand": {"reelWatchEndpoint": {"videoId": v(n)}}, "trackingParams": "SCRUBBED"}}

def ad_slot(n):
    return {"adSlotRenderer": {"adSlotMetadata": {"slotType": "SLOT_TYPE_IN_FEED"}, "fulfillmentContent": {
        "fulfilledLayout": {"tileRenderer": video_tile(n, "Synthetic advert video")["tileRenderer"]}}}}

def home_shelf(title, items, token=None, kind="TVHTML5_SHELF_RENDERER_TYPE_DEFAULT", lockup=True):
    hl = {"items": items}
    if token: hl["continuations"] = cont(token)
    s = {"content": {"horizontalListRenderer": hl}, "tvhtml5ShelfRendererType": kind, "trackingParams": "SCRUBBED"}
    if title is not None:
        s["headerRenderer"] = {"shelfHeaderRenderer": {"avatarLockup": {"avatarLockupRenderer": {
            "title": {"runs": [{"text": title}]}}}} if lockup else {"title": text(title)}}
    return {"shelfRenderer": s}

ADS = [{"adsControlFlowOpportunityReceivedCommand": {"opportunityType": "OPPORTUNITY_TYPE_ORGANIC_BROWSE_RESPONSE_RECEIVED",
    "adSlotAndLayoutMetadata": [{"tileRenderer": video_tile(48, "Synthetic advert video")["tileRenderer"]}]}}]
GRID = "TVHTML5_SHELF_RENDERER_TYPE_GRID_XL"
S["home-2025"] = [
    ex("browse", "default", dict(browse({"sectionListRenderer": {"contents": [
        home_shelf("Synthetic recommended row", [home_video(11, "Synthetic home eleven"), ad_slot(49),
            home_video(12, "Synthetic home twelve"), home_video(13, "Synthetic home thirteen", resume=40)],
            "4qmFsgSyntheticHomeRecShelf"),
        home_shelf("Synthetic shorts row", [shorts_tile(40, "Synthetic short forty"), shorts_tile(41, "Synthetic short one")],
                   "4qmFsgSyntheticHomeShortsShelf", kind="TVHTML5_SHELF_RENDERER_TYPE_SHORTS"),
        home_shelf(None, [home_video(14, "Synthetic home fourteen"), home_video(15, "Synthetic home fifteen")], kind=GRID),
        home_shelf(None, [home_video(16, "Synthetic home sixteen"), shorts_tile(42, "Synthetic short two")], kind=GRID),
        home_shelf(None, [shorts_tile(43, "Synthetic short three")], "4qmFsgSyntheticHomeOnlyShorts"),
        home_shelf("Synthetic top channels", [channel_tile(CH3, "Synthetic Channel Three"), channel_tile(CH4, "Synthetic Channel Four")],
                   "4qmFsgSyntheticHomeChannelsShelf"),
        home_shelf("Synthetic mixes row", [playlist_tile(PUB, "Synthetic public playlist", 12)], lockup=False),
        {"adSlotRenderer": {"fulfillmentContent": {"fulfilledLayout": {"shelfRenderer": home_shelf("Synthetic advert row",
            [video_tile(47, "Synthetic advert video")])["shelfRenderer"]}}}},
    ], "continuations": cont("4qmFsgSyntheticHomePage2")}}), onResponseReceivedActions=ADS)),
    ex("browse", "4qmFsgSyntheticHomePage2", continuation("sectionListContinuation", {"contents": [
        home_shelf(None, [home_video(17, "Synthetic home seventeen"), home_video(14, "Synthetic home fourteen")], kind=GRID),
        home_shelf("Synthetic topic row", [home_video(18, "Synthetic home eighteen", channel=CH4,
                                                      channel_name="Synthetic Channel Four")]),
    ], "continuations": cont("4qmFsgSyntheticHomePage3")})),
    ex("browse", "4qmFsgSyntheticHomePage3", continuation("sectionListContinuation", {"contents": [
        home_shelf("Synthetic last row", [home_video(19, "Synthetic home nineteen")]),
    ]})),
]

def home_video_2026(n, title, channel_name="Synthetic Channel Five", **kw):
    """2026 recommended tile: plain channel run, long-press opens an engagement panel; no channel ID anywhere."""
    t = video_tile(n, title, channel=None, channel_name=channel_name, **kw)
    t["tileRenderer"]["onLongPressCommand"] = {"clickTrackingParams": "SCRUBBED", "showEngagementPanelEndpoint": {
        "identifier": {"tag": "SyntheticPanelTag"}, "globalConfiguration": {"params": "SCRUBBED"}}}
    return t

S["home-2026"] = [
    ex("browse", "default", browse({"sectionListRenderer": {"contents": [
        home_shelf("Synthetic panel row", [home_video_2026(21, "Synthetic home twentyone"),
            home_video_2026(22, "Synthetic home twentytwo", resume=25)], "4qmFsgSyntheticPanelShelf"),
        home_shelf(None, [home_video_2026(23, "Synthetic home twentythree")], kind=GRID),
    ]}})),
]

def line2_2026(views, ago, badge=False):
    """The real 2026 TV tile metadata line (recorded shape, key names only): optional badges, the views text with an
    accessibility label, a "•" item, the relative date; all already localized for `hl`."""
    items = [{"lineItemRenderer": {"badge": {"metadataBadgeRenderer": {"style": "BADGE_STYLE_TYPE_SIMPLE",
                                                                       "label": "4K"}}}}] if badge else []
    items.append({"lineItemRenderer": {"text": {"simpleText": views, "accessibility": {
        "accessibilityData": {"label": views}}}}})
    if ago:
        items += [{"lineItemRenderer": {"text": text("•")}}, {"lineItemRenderer": {"text": text(ago)}}]
    return items

for lang, rows in {
    "ru": [("1,2 тыс. просмотров", "3 дня назад", True), ("5 млн просмотров", "1 год назад", False),
           ("870 просмотров", None, False)],
    "en": [("1.2K views", "3 days ago", True), ("5M views", "1 year ago", False), ("870 views", None, False)],
}.items():
    S["home-2026-" + lang] = [
        ex("browse", "default", browse({"sectionListRenderer": {"contents": [
            home_shelf("Synthetic panel row", [home_video_2026(51 + i, "Synthetic metadata %d" % i,
                                                               line2=line2_2026(*row)) for i, row in enumerate(rows)],
                       "4qmFsgSyntheticPanelShelf"),
        ]}})),
    ]

def unknown_tile(n, title):
    """A tile shape the parser does not know: no ID, no endpoint it understands."""
    return {"tileRenderer": {"style": "TILE_STYLE_YTLR_DEFAULT", "contentType": "TILE_CONTENT_TYPE_SYNTHETIC_NEW",
        "header": {"tileHeaderRenderer": {"thumbnail": thumbs(v(n))}},
        "metadata": {"tileMetadataRenderer": {"title": text(title)}},
        "onSelectCommand": {"syntheticNewEndpoint": {"token": "SCRUBBED"}}, "trackingParams": "SCRUBBED"}}

S["home-unknown-tiles"] = [
    ex("browse", "default", browse({"sectionListRenderer": {"contents": [
        home_shelf("Synthetic unknown row", [unknown_tile(24, "Synthetic unknown twentyfour"),
                                             shorts_tile(44, "Synthetic short four")]),
    ]}})),
]

def chip(title, reload=None, nxt=None):
    c = {"text": text(title), "trackingParams": "SCRUBBED"}
    hl = {"items": []}
    if reload: hl["continuations"] = [{"reloadContinuationData": {"continuation": reload, "clickTrackingParams": "SCRUBBED"}}]
    if nxt: hl["continuations"] = cont(nxt)
    c["content"] = {"horizontalListRenderer": hl}
    return {"chipCloudChipRenderer": c}

S["home-chips"] = [
    ex("browse", "default", browse({"sectionListRenderer": {"contents": [
        {"shelfRenderer": {"headerRenderer": {"chipCloudRenderer": {"chips": [
            chip("Synthetic chip recommended", reload="4qmFsgSyntheticChipRecommended"),
            chip("Synthetic chip live", reload="4qmFsgSyntheticChipLive"),
            chip("Synthetic chip without token"),
            chip(" ", reload="4qmFsgSyntheticChipBlank"),
            chip("Synthetic chip next", nxt="4qmFsgSyntheticChipNext"),
        ]}}, "content": {"horizontalListRenderer": {"items": [], "continuations": [
            {"reloadContinuationData": {"continuation": "4qmFsgSyntheticChipRecommended"}}]}},
            "trackingParams": "SCRUBBED"}},
        home_shelf("Synthetic chips first row", [home_video(21, "Synthetic chips twentyone")], lockup=False),
    ]}})),
    ex("browse", "4qmFsgSyntheticChipRecommended", continuation("sectionListContinuation", {"contents": [
        home_shelf("Synthetic chip shelf", [home_video(22, "Synthetic chips twentytwo")], "4qmFsgSyntheticChipShelfMore"),
    ], "continuations": cont("4qmFsgSyntheticChipPage2")})),
    ex("browse", "4qmFsgSyntheticChipLive", continuation("horizontalListContinuation", {
        "items": [home_video(23, "Synthetic chips twentythree", live=True), home_video(24, "Synthetic chips twentyfour")],
        "continuations": cont("4qmFsgSyntheticChipLiveMore")})),
]

def nav_tab(title, content):
    return {"tabRenderer": {"title": title, "content": {"tvSurfaceContentRenderer": {"content": content}}}}
S["home-nav"] = [
    ex("browse", "default", dict(RC, contents={"tvBrowseRenderer": {"content": {"tvSecondaryNavRenderer": {"sections": [
        {"tvSecondaryNavSectionRenderer": {"tabs": [
            nav_tab("Home", {"sectionListRenderer": {"contents": [
                home_shelf("Synthetic first tab", [home_video(25, "Synthetic nav twentyfive")])]}}),
            nav_tab("Other", {"sectionListRenderer": {"contents": [
                home_shelf("Synthetic second tab", [home_video(26, "Synthetic nav twentysix")])]}}),
        ]}}]}}}})),
]

S["home-topics"] = [
    ex("browse", "FEtopics_music", browse({"sectionListRenderer": {"contents": [
        {"shelfRenderer": {"headerRenderer": {"chipCloudRenderer": {"chips": [
            chip("Synthetic topic chip", reload="4qmFsgSyntheticTopicChip")]}}}},
        home_shelf("Synthetic music row", [home_video(31, "Synthetic music thirtyone")]),
    ], "continuations": cont("4qmFsgSyntheticMusicPage2")}})),
    ex("browse", "4qmFsgSyntheticMusicPage2", continuation("sectionListContinuation", {"contents": [
        home_shelf("Synthetic music more", [home_video(32, "Synthetic music thirtytwo")]),
    ]})),
    ex("browse", "FEtopics_gaming", browse({"sectionListRenderer": {"contents": [
        home_shelf("Synthetic gaming row", [home_video(33, "Synthetic gaming thirtythree")])]}})),
    ex("browse", "FEtopics_news", browse({"sectionListRenderer": {"contents": [
        home_shelf("Synthetic news row", [home_video(34, "Synthetic news thirtyfour")])]}})),
    ex("browse", "FEtopics_sports", browse({"sectionListRenderer": {"contents": [
        home_shelf("Synthetic sports row", [home_video(35, "Synthetic sports thirtyfive")])]}})),
]

shutil.rmtree(ROOT, ignore_errors=True)
for name, exchanges in S.items():
    d = os.path.join(ROOT, name)
    os.makedirs(d)
    for i, e in enumerate(exchanges):
        with gzip.GzipFile(os.path.join(d, "%04d.json.gz" % i), "wb", mtime=0) as f:
            f.write(json.dumps(e, ensure_ascii=False, separators=(",", ":")).encode())
print("scenarios:", len(S))
