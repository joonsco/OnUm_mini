package com.joonsco.onummini;

import android.app.PendingIntent;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.DefaultAudioSink;
import androidx.media3.session.MediaSession;
import androidx.media3.session.MediaSessionService;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;

public final class PlaybackService extends MediaSessionService {
    static final String STATE = "playback";
    static final String TRACK_ID = "track";
    static final String POSITION = "position";
    static final String RECENT = "recent";
    static final String SHUFFLE = "shuffle";
    static final String REPEAT = "repeat";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private MediaSession session;
    private ExoPlayer player;
    private SharedPreferences state;
    private PlaybackEqualizer equalizer;

    private final Runnable checkpoint = new Runnable() {
        @Override public void run() {
            if (player != null && player.isPlaying()) savePosition();
            handler.postDelayed(this, 5_000);
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        state = getSharedPreferences(STATE, MODE_PRIVATE);
        // 화면이 닫혀도 서비스가 재생 엔진과 시스템 미디어 세션을 유지한다.
        equalizer = new PlaybackEqualizer(getSharedPreferences(PlaybackEqualizer.PREFERENCES, MODE_PRIVATE));
        DefaultRenderersFactory renderers = new DefaultRenderersFactory(this) {
            @Override protected AudioSink buildAudioSink(Context context, boolean floatOutput, boolean playbackParams) {
                // EQ를 PCM 경로에 연결해 블루투스와 스피커 모두에 같은 설정을 적용한다.
                return new DefaultAudioSink.Builder(context)
                        .setEnableFloatOutput(floatOutput)
                        .setEnableAudioOutputPlaybackParameters(playbackParams)
                        .setAudioProcessors(new AudioProcessor[]{equalizer}).build();
            }
        };
        player = new ExoPlayer.Builder(this, renderers).build();
        player.setAudioAttributes(new AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true);
        player.setHandleAudioBecomingNoisy(true);
        player.setShuffleModeEnabled(state.getBoolean(SHUFFLE, false));
        player.setRepeatMode(state.getInt(REPEAT, Player.REPEAT_MODE_OFF));
        player.addListener(new Player.Listener() {
            @Override public void onMediaItemTransition(MediaItem item, int reason) {
                if (item != null) saveRecent(item.mediaId);
            }

            @Override public void onEvents(Player source, Player.Events events) {
                if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_POSITION_DISCONTINUITY,
                        Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                        Player.EVENT_REPEAT_MODE_CHANGED)) savePosition();
            }
        });
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        session = new MediaSession.Builder(this, player).setSessionActivity(open)
                .setCallback(new MediaSession.Callback() {
                    @Override public ListenableFuture<List<MediaItem>> onAddMediaItems(
                            MediaSession source, MediaSession.ControllerInfo client, List<MediaItem> items) {
                        if (!getPackageName().equals(client.getPackageName())) {
                            return Futures.immediateFailedFuture(new SecurityException("Only OnUm mini can change the library queue"));
                        }
                        try {
                            // 컨트롤러가 보낸 ID를 앱 보관함 파일로 변환하며 외부 경로는 받지 않는다.
                            MusicLibrary library = new MusicLibrary(PlaybackService.this);
                            List<MusicLibrary.Track> tracks = library.snapshot();
                            List<MediaItem> resolved = new ArrayList<>();
                            for (MediaItem item : items) {
                                MusicLibrary.Track track = tracks.stream()
                                        .filter(candidate -> candidate.id().equals(item.mediaId))
                                        .findFirst().orElseThrow(() -> new IllegalArgumentException("Track not found"));
                                File file = library.file(track);
                                resolved.add(new MediaItem.Builder().setMediaId(track.id()).setUri(Uri.fromFile(file))
                                        .setMediaMetadata(new MediaMetadata.Builder()
                                                .setTitle(track.title()).setArtist(track.artist())
                                                .setAlbumTitle(track.album()).build()).build());
                            }
                            return Futures.immediateFuture(resolved);
                        } catch (Exception error) {
                            return Futures.immediateFailedFuture(error);
                        }
                    }
                }).build();
        handler.post(checkpoint);
    }

    @Override public MediaSession onGetSession(MediaSession.ControllerInfo controller) {
        return session;
    }

    // 재생 중에는 주기적으로, 탐색하거나 일시정지할 때는 즉시 재생 위치를 저장한다.
    private void savePosition() {
        if (player == null) return;
        SharedPreferences.Editor update = state.edit()
                .putBoolean(SHUFFLE, player.getShuffleModeEnabled()).putInt(REPEAT, player.getRepeatMode());
        MediaItem item = player.getCurrentMediaItem();
        if (item != null) update.putString(TRACK_ID, item.mediaId).putLong(POSITION, player.getCurrentPosition());
        update.apply();
    }

    private void saveRecent(String id) {
        JSONArray recent = new JSONArray().put(id);
        try {
            JSONArray previous = new JSONArray(state.getString(RECENT, "[]"));
            for (int i = 0; i < previous.length() && recent.length() < 30; i++) {
                String value = previous.getString(i);
                if (!value.equals(id)) recent.put(value);
            }
        } catch (Exception ignored) {
            // 저장된 기록이 손상된 경우부터 다시 최근 재생을 쌓는다.
        }
        state.edit().putString(RECENT, recent.toString()).apply();
    }

    @Override public void onDestroy() {
        handler.removeCallbacks(checkpoint);
        savePosition();
        if (session != null) session.release();
        if (equalizer != null) equalizer.close();
        equalizer = null;
        if (player != null) player.release();
        player = null;
        session = null;
        super.onDestroy();
    }
}
