"""Generates the synthetic innertube fixtures from documented TVHTML5 response shapes (no real account data).

Usage: python3 tools/generate_synthetic_fixtures.py src/jvmCommonTest/resources/fixtures
Replaced by `./gradlew :data:youtube-innertube:recordFixtures` once a dedicated test account records real ones.
"""
import gzip, json, os, shutil, sys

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
               start=None, live=False, thumb=None, channel_in_menu=False, views="1,234 views"):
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
                {"lineRenderer": {"items": [{"lineItemRenderer": {"text": text(views)}},
                                            {"lineItemRenderer": {"text": text("2 days ago")}}]}}]}},
            "onSelectCommand": {"clickTrackingParams": "SCRUBBED", "watchEndpoint": watch},
            "trackingParams": "SCRUBBED"}
    if channel and channel_in_menu:
        tile["menu"] = {"menuRenderer": {"items": [{"menuNavigationItemRenderer": {
            "text": text("Go to channel"), "navigationEndpoint": {"browseEndpoint": {"browseId": channel}}}}]}}
    return {"tileRenderer": tile}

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
        shelf("Today", [video_tile(1, "Synthetic video one"), video_tile(2, "Synthetic video two", duration="1:02:03")],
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
    ]}})),
]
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
S["playlist-wl"] = [ex("browse", "VLWL", plist("WL", [video_tile(1, "Synthetic video one", resume=30), video_tile(5, "Synthetic video five")]))]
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

shutil.rmtree(ROOT, ignore_errors=True)
for name, exchanges in S.items():
    d = os.path.join(ROOT, name)
    os.makedirs(d)
    for i, e in enumerate(exchanges):
        with gzip.GzipFile(os.path.join(d, "%04d.json.gz" % i), "wb", mtime=0) as f:
            f.write(json.dumps(e, ensure_ascii=False, separators=(",", ":")).encode())
print("scenarios:", len(S))
