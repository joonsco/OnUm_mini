package com.joonsco.onummini;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.ComponentName;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.LruCache;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.session.MediaController;
import androidx.media3.session.SessionToken;
import com.google.common.util.concurrent.ListenableFuture;
import org.json.JSONArray;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class MainActivity extends Activity {
    private static final int BACKGROUND = 0xff1b1c1e, SURFACE = 0xff28292e, DOCK = 0xff303035;
    private static final int ACCENT = 0xffff913b, MUTED = 0xffb5b5b8;
    private static final int PICK_AUDIO = 1;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final ExecutorService waveformWorker = Executors.newSingleThreadExecutor();
    private Future<?> waveformJob;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<MusicLibrary.Track> recent = new ArrayList<>();
    private static final int[] DISC_COLORS = {
        0xffa36e45, 0xff395061, 0xff514e49, 0xff784438, 0xff386959, 0xff6b5282,
        0xff75693b, 0xff85475c, 0xff455e7d, 0xff57663b, 0xff476e78, 0xff855947
    };
    private final LruCache<String, Bitmap> coverCache = new LruCache<>(8 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap image) { return image.getAllocationByteCount(); }
    };
    private final Set<String> missingCovers = new HashSet<>();
    private final Map<String, List<WeakReference<Cover>>> pendingCovers = new HashMap<>();
    private int coverColumns = 3;
    private final Set<String> expandedPlaylists = new HashSet<>();
    private SharedPreferences eqSettings;
    private boolean coverSpinning;
    private long spinStarted, spinElapsed;

    private MediaController player;
    private ListenableFuture<MediaController> controllerFuture;
    private MusicLibrary library;
    private MusicCollections collections;
    private final List<Uri> pendingSharedAudio = new ArrayList<>();
    private List<MusicLibrary.Track> tracks = new ArrayList<>();
    private MusicLibrary.Track current;
    private Bitmap artwork;
    private float[] waveform = new float[0];
    private WaveformView waveformView;
    private Cover playerCover;
    private String tab = "Home", section = "Songs", query = "";
    private boolean nowPlaying, importing, dragging;
    private LinearLayout root, results;
    private SeekBar seek;
    private TextView elapsed, duration, playbackButton, miniButton;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            syncPlayback();
            handler.postDelayed(this, 250);
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        collections = new MusicCollections(this);
        eqSettings = getSharedPreferences(PlaybackEqualizer.PREFERENCES, MODE_PRIVATE);
        if (state == null) receiveSharedAudio(getIntent());
        int savedColumns = getPreferences(MODE_PRIVATE).getInt("coverColumns", 3);
        if (savedColumns >= 2 && savedColumns <= 4) coverColumns = savedColumns;
        SessionToken token = new SessionToken(this, new ComponentName(this, PlaybackService.class));
        controllerFuture = new MediaController.Builder(this, token).buildAsync();
        controllerFuture.addListener(() -> {
            if (isDestroyed()) return;
            try {
                player = controllerFuture.get();
                player.addListener(new Player.Listener() {
                    @Override public void onMediaItemTransition(MediaItem item, int reason) {
                        selectCurrent(item);
                    }

                    @Override public void onIsPlayingChanged(boolean playing) {
                        syncPlayback();
                    }

                    @Override public void onPlayerError(PlaybackException failure) {
                        tell(getString(R.string.playback_error, failure.getErrorCodeName()));
                    }
                });
                connectPlayback();
            } catch (Exception failure) {
                tell(getString(R.string.playback_connection_error));
            }
        }, this::runOnUiThread);
        render();
        io.execute(() -> {
            try {
                MusicLibrary opened = new MusicLibrary(this);
                List<MusicLibrary.Track> saved = opened.snapshot();
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    library = opened;
                    tracks = saved;
                    connectPlayback();
                    importPendingShares();
                });
            } catch (Exception failure) {
                runOnUiThread(() -> tell(getString(R.string.library_error)));
            }
        });
        handler.post(tick);
    }

    // 공개용 정책과 동일한 문서를 네트워크 연결 없이 앱 안에서 표시한다.
    private void showPrivacyPolicy() {
        try (java.io.InputStream input = getAssets().open("index.html")) {
            java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int count;
            while ((count = input.read(buffer)) != -1) bytes.write(buffer, 0, count);
            String html = new String(bytes.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
            String contents = html.substring(html.indexOf("<main>") + 6, html.indexOf("</main>"));
            new AlertDialog.Builder(this).setTitle(getString(R.string.privacy_policy))
                    .setMessage(android.text.Html.fromHtml(contents, android.text.Html.FROM_HTML_MODE_COMPACT))
                    .setPositiveButton(android.R.string.ok, null).show();
        } catch (java.io.IOException error) {
            tell(getString(R.string.privacy_error));
        }
    }

    private void pickAudio() {
        if (library == null || importing) return;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        // 클라우드 제공자가 음원 MIME 유형을 모를 때도 선택할 수 있게 한다.
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"audio/*", "application/octet-stream"});
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(intent, PICK_AUDIO);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != PICK_AUDIO || result != RESULT_OK || data == null) return;
        importTracks(audioUris(data), false);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        receiveSharedAudio(intent);
    }

    // 드라이브·드롭박스 같은 제공자에서 공유한 content URI만 받아 즉시 복사한다.
    private void receiveSharedAudio(Intent intent) {
        if (intent == null || (!Intent.ACTION_SEND.equals(intent.getAction())
                && !Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction()))) return;
        for (Uri uri : audioUris(intent)) {
            if (!pendingSharedAudio.contains(uri)) pendingSharedAudio.add(uri);
        }
        importPendingShares();
    }

    private List<Uri> audioUris(Intent intent) {
        List<Uri> uris = new ArrayList<>();
        if (intent.getClipData() != null) {
            for (int i = 0; i < intent.getClipData().getItemCount(); i++) {
                Uri uri = intent.getClipData().getItemAt(i).getUri();
                if (uri != null) uris.add(uri);
            }
        }
        if (intent.getData() != null) uris.add(intent.getData());
        if (Intent.ACTION_SEND.equals(intent.getAction())) {
            android.os.Parcelable shared = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (shared instanceof Uri uri) uris.add(uri);
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction())) {
            ArrayList<?> shared = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (shared != null) for (Object entry : shared) if (entry instanceof Uri uri) uris.add(uri);
        }
        List<Uri> permitted = new ArrayList<>();
        for (Uri uri : uris) if (uri != null && "content".equals(uri.getScheme()) && !permitted.contains(uri)) permitted.add(uri);
        return permitted;
    }

    private void importPendingShares() {
        if (library == null || importing || pendingSharedAudio.isEmpty()) return;
        List<Uri> next = new ArrayList<>(pendingSharedAudio);
        pendingSharedAudio.clear();
        importTracks(next, false);
    }

    // 파일 복사와 메타데이터 읽기는 작업 스레드에서 수행한다.
    private void importTracks(List<Uri> uris, boolean sample) {
        if (library == null || importing || (!sample && uris.isEmpty())) return;
        importing = true;
        tell(getString(R.string.importing_audio));
        io.execute(() -> {
            List<String> failures = new ArrayList<>();
            if (sample) {
                try { library.importSample(); }
                catch (Exception error) { failures.add(getString(R.string.test_audio)); }
            } else {
                for (Uri uri : uris) {
                    try { library.importUri(uri); }
                    catch (Exception error) { failures.add(error.getLocalizedMessage() == null ? getString(R.string.audio_file) : error.getLocalizedMessage()); }
                }
            }
            List<MusicLibrary.Track> imported = library.snapshot();
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                tracks = imported;
                importing = false;
                importPendingShares();
                if (!failures.isEmpty()) {
                    new AlertDialog.Builder(this).setTitle(getString(R.string.import_partial_error))
                            .setMessage(String.join("\n", failures))
                            .setPositiveButton(android.R.string.ok, null).show();
                }
                if (sample) {
                    // 이전에 가져온 곡이 있어도 테스트 음원을 직접 선택한다.
                    for (MusicLibrary.Track track : tracks) {
                        if (track.id().equals(MusicLibrary.SAMPLE_ID)) {
                            play(track);
                            return;
                        }
                    }
                }
                render();
            });
        });
    }

    // 서비스가 이미 재생 중이면 현재 곡에 연결하고, 새 세션에서는 마지막 위치를 일시정지 상태로 연다.
    private void connectPlayback() {
        if (library == null || player == null) { render(); return; }
        SharedPreferences saved = getSharedPreferences(PlaybackService.STATE, MODE_PRIVATE);
        recent.clear();
        try {
            JSONArray ids = new JSONArray(saved.getString(PlaybackService.RECENT, "[]"));
            for (int i = 0; i < ids.length(); i++) {
                MusicLibrary.Track track = findTrack(ids.getString(i));
                if (track != null) recent.add(track);
            }
        } catch (Exception ignored) {
            // 저장된 최근 재생을 읽을 수 없어도 보관함은 열 수 있다.
        }
        MediaItem existing = player.getCurrentMediaItem();
        if (existing != null) {
            selectCurrent(existing);
        } else {
            MusicLibrary.Track previous = findTrack(saved.getString(PlaybackService.TRACK_ID, ""));
            if (previous != null) {
                List<MusicLibrary.Track> queue = restoredQueue(saved);
                if (!queue.contains(previous)) queue = tracks;
                prepare(previous, Math.max(0, saved.getLong(PlaybackService.POSITION, 0)), false, queue);
            }
            render();
        }
    }

    private MusicLibrary.Track findTrack(String id) {
        for (MusicLibrary.Track track : tracks) if (track.id().equals(id)) return track;
        return null;
    }

    private void selectCurrent(MediaItem item) {
        if (item == null) return;
        MusicLibrary.Track track = findTrack(item.mediaId);
        if (track == null || track == current) return;
        current = track;
        spinElapsed = 0;
        spinStarted = SystemClock.uptimeMillis();
        recent.remove(track);
        recent.add(0, track);
        if (recent.size() > 30) recent.remove(recent.size() - 1);
        artwork = null;
        waveform = new float[0];
        loadArt(track);
        loadWaveform(track);
        render();
    }

    // 미디어 세션에는 파일 경로 대신 보관함 ID를 전달한다.
    private void play(MusicLibrary.Track track) {
        getSharedPreferences(PlaybackService.STATE, MODE_PRIVATE).edit().remove("playlistQueue").apply();
        prepare(track, 0, true, tracks);
    }

    private void playPlaylist(MusicCollections.Playlist list, List<MusicLibrary.Track> songs, MusicLibrary.Track first) {
        if (songs.isEmpty() || player == null) return;
        getSharedPreferences(PlaybackService.STATE, MODE_PRIVATE).edit()
                .putString("playlistQueue", new JSONArray(list.trackIds()).toString()).apply();
        prepare(first, 0, true, songs);
    }

    // 앱을 다시 열면 마지막 곡과 함께 활성 재생목록의 순서도 복원한다.
    private List<MusicLibrary.Track> restoredQueue(SharedPreferences saved) {
        try {
            JSONArray ids = new JSONArray(saved.getString("playlistQueue", "[]"));
            List<String> list = new ArrayList<>();
            for (int i = 0; i < ids.length(); i++) list.add(ids.getString(i));
            return tracksFor(list);
        } catch (org.json.JSONException ignored) {
            return tracks;
        }
    }

    private void prepare(MusicLibrary.Track track, long position, boolean playNow, List<MusicLibrary.Track> queue) {
        if (library == null || player == null) return;
        List<MediaItem> items = new ArrayList<>();
        for (MusicLibrary.Track entry : queue) {
            items.add(new MediaItem.Builder().setMediaId(entry.id()).build());
        }
        int index = queue.indexOf(track);
        if (index < 0) return;
        player.setMediaItems(items, index, position);
        player.prepare();
        if (playNow) player.play();
    }

    private void loadArt(MusicLibrary.Track track) {
        if (library == null) return;
        io.execute(() -> {
            Bitmap image = readArt(track, 800);
            runOnUiThread(() -> {
                if (!isDestroyed() && current == track && image != null) {
                    artwork = image;
                    render();
                }
            });
        });
    }

    // 실제 앨범 커버가 있으면 타일 크기에 맞춰 읽고, 같은 앨범 커버 읽기 요청을 합친다.
    private void loadRecentArt(MusicLibrary.Track track, Cover tile) {
        if (library == null || missingCovers.contains(track.id())) return;
        Bitmap cached = coverCache.get(track.id());
        if (cached != null) { tile.showImage(cached); return; }
        List<WeakReference<Cover>> existing = pendingCovers.get(track.id());
        if (existing != null) {
            existing.add(new WeakReference<>(tile));
            return;
        }
        List<WeakReference<Cover>> waiting = new ArrayList<>();
        waiting.add(new WeakReference<>(tile));
        pendingCovers.put(track.id(), waiting);
        io.execute(() -> {
            Bitmap image = readArt(track, 420);
            runOnUiThread(() -> {
                pendingCovers.remove(track.id());
                if (isDestroyed()) return;
                if (image == null) { missingCovers.add(track.id()); return; }
                coverCache.put(track.id(), image);
                for (WeakReference<Cover> reference : waiting) {
                    Cover cover = reference.get();
                    if (cover != null) cover.showImage(image);
                }
            });
        });
    }

    private Bitmap readArt(MusicLibrary.Track track, int maxSize) {
        MediaMetadataRetriever reader = new MediaMetadataRetriever();
        try {
            reader.setDataSource(library.file(track).getAbsolutePath());
            byte[] raw = reader.getEmbeddedPicture();
            if (raw == null) return null;
            BitmapFactory.Options size = new BitmapFactory.Options();
            size.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(raw, 0, raw.length, size);
            size.inSampleSize = 1;
            while (Math.max(size.outWidth, size.outHeight) / size.inSampleSize > maxSize * 2) {
                size.inSampleSize *= 2;
            }
            size.inJustDecodeBounds = false;
            return BitmapFactory.decodeByteArray(raw, 0, raw.length, size);
        } catch (Exception ignored) {
            // 포함된 이미지가 없거나 열 수 없을 때는 바이닐을 사용한다.
            return null;
        } finally {
            try { reader.release(); } catch (Exception ignored) { }
        }
    }

    private int discColor(MusicLibrary.Track track) {
        // 저장된 곡 ID가 같으면 홈 순서나 그리드가 바뀌어도 같은 색을 쓴다.
        return DISC_COLORS[Math.floorMod(track.id().hashCode(), DISC_COLORS.length)];
    }

    private void render() {
        seek = null;
        waveformView = null;
        playerCover = null;
        miniButton = null;
        playbackButton = null;
        int screen = getResources().getDisplayMetrics().widthPixels;
        root = column();
        root.setBackgroundColor(BACKGROUND);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        setContentView(root);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(false);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout content = column();
        content.setPadding(dp(14), 0, dp(14), dp(12));
        scroll.addView(content);
        if (nowPlaying && current != null) {
            showPlayer(content, screen - dp(28));
            syncPlayback();
            return;
        }
        LinearLayout header = row();
        TextView brand = label(tab.equals("Home") ? "OnUm" : navigationTitle(tab), 31, tab.equals("Home") ? ACCENT : Color.WHITE);
        brand.setTypeface(null, Typeface.BOLD);
        header.addView(brand);
        if (tab.equals("Home")) {
            TextView mini = label(" mini", 17, MUTED);
            header.addView(mini);
        }
        header.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        TextView menu = action("⚙", getString(R.string.music_options), () -> {});
        menu.setOnClickListener(view -> {
            PopupMenu options = new PopupMenu(this, view);
            options.getMenu().add(getString(R.string.import_cloud)).setOnMenuItemClickListener(item -> { pickAudio(); return true; });
            if ((getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
                options.getMenu().add(getString(R.string.test_audio_add)).setOnMenuItemClickListener(item -> {
                    importTracks(java.util.Collections.emptyList(), true);
                    return true;
                });
            }
            options.getMenu().add(getString(R.string.privacy_policy)).setOnMenuItemClickListener(item -> {
                showPrivacyPolicy();
                return true;
            });
            options.show();
        });
        header.addView(menu, square(44));
        content.addView(header);
        boolean searchable = tab.equals("Home") || tab.equals("Library");
        if (searchable) addSearch(content);
        results = column();
        content.addView(results);
        renderResults();
        showDock();
        syncPlayback();
    }

    private void addSearch(LinearLayout content) {
        EditText field = new EditText(this);
        field.setSingleLine(true);
        field.setTextColor(Color.WHITE);
        field.setHintTextColor(MUTED);
        field.setHint(getString(R.string.search_music));
        field.setText(query);
        field.setTextSize(15);
        field.setPadding(dp(14), 0, dp(14), 0);
        field.setBackground(box(SURFACE, 9));
        content.setFocusableInTouchMode(true);
        content.requestFocus();
        add(content, field, 46, 8);
        field.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                query = text.toString();
                renderResults();
            }
            @Override public void afterTextChanged(Editable text) {}
        });
    }

    private void renderResults() {
        results.removeAllViews();
        if (!query.trim().isEmpty() && (tab.equals("Home") || tab.equals("Library"))) {
            boolean any = false;
            for (MusicLibrary.Track track : tracks) {
                if (track.matches(query)) { addTrack(results, track); any = true; }
            }
            if (!any) add(results, label(getString(R.string.no_matches), 16, MUTED), -2, 16);
            return;
        }
        switch (tab) {
            case "Home" -> showHome(results);
            case "Library" -> showLibrary(results);
            case "Lists" -> showPlaylists(results);
            case "EQ" -> showEqualizer(results);
            default -> { }
        }
    }

    private void showEqualizer(LinearLayout content) {
        Switch enabled = new Switch(this);
        enabled.setText(getString(R.string.eq_enable));
        enabled.setTextColor(Color.WHITE);
        enabled.setChecked(eqSettings.getBoolean(PlaybackEqualizer.ENABLED, false));
        enabled.setOnCheckedChangeListener((button, checked) ->
                eqSettings.edit().putBoolean(PlaybackEqualizer.ENABLED, checked).apply());
        add(content, enabled, 48, 12);

        int max = PlaybackEqualizer.MAX_GAIN;
        for (int hz : PlaybackEqualizer.FREQUENCIES) {
            String frequency = getString(R.string.eq_frequency, PlaybackEqualizer.frequency(eqSettings, hz));
            String key = PlaybackEqualizer.gainKey(hz);
            int saved = Math.max(-max, Math.min(max, eqSettings.getInt(key, 0)));
            TextView value = label(eqBandText(frequency, saved), 15, Color.WHITE);
            LinearLayout header = row();
            header.addView(value, new LinearLayout.LayoutParams(0, -2, 1));
            TextView edit = action("⋯", getString(R.string.eq_band_options, frequency), () -> editEqualizerBand(hz));
            header.addView(edit, square(44));
            add(content, header, 44, 0);
            SeekBar band = new SeekBar(this);
            band.setMax(max * 2);
            band.setProgress(saved + max);
            band.setContentDescription(frequency);
            band.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                    int gain = progress - max;
                    value.setText(eqBandText(frequency, gain));
                    if (fromUser) eqSettings.edit().putInt(key, gain).apply();
                }
                @Override public void onStartTrackingTouch(SeekBar bar) {}
                @Override public void onStopTrackingTouch(SeekBar bar) {}
            });
            add(content, band, 40, 0);
        }
        String flat = getString(R.string.eq_reset);
        add(content, action(flat, flat, () -> {
            SharedPreferences.Editor reset = eqSettings.edit();
            for (int hz : PlaybackEqualizer.FREQUENCIES) {
                reset.remove(PlaybackEqualizer.gainKey(hz))
                        .remove(PlaybackEqualizer.frequencyKey(hz)).remove(PlaybackEqualizer.qKey(hz));
            }
            reset.apply();
            renderResults();
        }), 48, 12);
    }

    // 각 대역의 중심 주파수와 Q를 조정하고 한 번에 저장한다.
    private void editEqualizerBand(int hz) {
        LinearLayout fields = column();
        fields.setPadding(dp(20), dp(8), dp(20), 0);
        Locale locale = getResources().getConfiguration().getLocales().get(0);
        EditText frequency = new EditText(this);
        frequency.setKeyListener(android.text.method.DigitsKeyListener.getInstance(locale, false, false));
        EditText q = new EditText(this);
        q.setKeyListener(android.text.method.DigitsKeyListener.getInstance(locale, false, true));
        java.text.NumberFormat number = java.text.NumberFormat.getNumberInstance(locale);
        number.setGroupingUsed(false);
        frequency.setText(number.format(PlaybackEqualizer.frequency(eqSettings, hz)));
        q.setText(number.format(PlaybackEqualizer.qTenths(eqSettings, hz) / 10.0));
        TextView frequencyLabel = new TextView(this);
        frequencyLabel.setText(R.string.eq_center_frequency);
        TextView qLabel = new TextView(this);
        qLabel.setText(R.string.eq_quality_factor);
        for (View view : new View[]{frequency, q}) view.setId(View.generateViewId());
        frequencyLabel.setLabelFor(frequency.getId());
        qLabel.setLabelFor(q.getId());
        fields.addView(frequencyLabel);
        fields.addView(frequency);
        fields.addView(qLabel);
        fields.addView(q);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.eq_settings).setView(fields)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.save, null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            double hzValue = parseEqNumber(number, frequency.getText().toString());
            double qValue = parseEqNumber(number, q.getText().toString());
            if (!(hzValue >= PlaybackEqualizer.MIN_HZ && hzValue <= PlaybackEqualizer.MAX_HZ)) {
                frequency.setError(getString(R.string.eq_frequency_range));
                return;
            }
            if (!(qValue * 10 >= PlaybackEqualizer.MIN_Q_TENTHS && qValue * 10 <= PlaybackEqualizer.MAX_Q_TENTHS)) {
                q.setError(getString(R.string.eq_q_range));
                return;
            }
            eqSettings.edit().putInt(PlaybackEqualizer.frequencyKey(hz), (int) Math.round(hzValue))
                    .putInt(PlaybackEqualizer.qKey(hz), (int) Math.round(qValue * 10)).apply();
            dialog.dismiss();
            renderResults();
        }));
        dialog.show();
    }

    private static double parseEqNumber(java.text.NumberFormat format, String value) {
        java.text.ParsePosition position = new java.text.ParsePosition(0);
        String input = value.trim();
        Number parsed = format.parse(input, position);
        if (parsed != null && position.getIndex() == input.length()) return parsed.doubleValue();
        return Double.NaN;
    }

    private String eqBandText(String frequency, int gain) {
        return getString(R.string.eq_band_value, frequency, gain);
    }

    // 최근 재생과 즐겨찾기는 홈에 표시하고 보관함 분류는 그대로 사용한다.
    private void showHome(LinearLayout content) {
        LinearLayout gridHeader = row();
        TextView recentHeading = label(getString(R.string.recently_played), 23, Color.WHITE);
        recentHeading.setTypeface(null, Typeface.BOLD);
        if (android.os.Build.VERSION.SDK_INT >= 28) recentHeading.setAccessibilityHeading(true);
        gridHeader.addView(recentHeading, new LinearLayout.LayoutParams(0, -2, 1));
        String gridName = gridName(coverColumns);
        TextView gridPicker = action(gridName + " ▾", getString(R.string.grid_description, gridName), () -> {});
        gridPicker.setTextSize(15);
        gridPicker.setPadding(dp(10), 0, dp(6), 0);
        gridPicker.setOnClickListener(view -> {
            PopupMenu menu = new PopupMenu(this, view);
            for (int columns = 2; columns <= 4; columns++) {
                menu.getMenu().add(1, columns, columns, gridName(columns)).setChecked(columns == coverColumns);
            }
            menu.getMenu().setGroupCheckable(1, true, true);
            menu.setOnMenuItemClickListener(item -> {
                coverColumns = item.getItemId();
                getPreferences(MODE_PRIVATE).edit().putInt("coverColumns", coverColumns).apply();
                renderResults();
                return true;
            });
            menu.show();
        });
        gridHeader.addView(gridPicker, new LinearLayout.LayoutParams(-2, dp(44)));
        add(content, gridHeader, -2, 9);

        // 선택한 열 수만큼 한 행을 채우고, 마지막 행의 빈 칸은 여백으로 남긴다.
        showCoverGrid(content, recent.subList(0, Math.min(coverColumns * coverColumns, recent.size())));
        heading(content, getString(R.string.favorites));
        List<MusicLibrary.Track> favorites = tracksFor(collections.favorites());
        if (favorites.isEmpty()) {
            add(content, label(getString(R.string.favorites_help), 14, MUTED), -2, 4);
        } else {
            showCoverGrid(content, favorites);
        }
        heading(content, getString(R.string.library));
        String[] sections = {"Songs", "Albums", "Artists", "Playlists"};
        String[] symbols = {"♪", "◉", "♟", "≡"};
        for (int i = 0; i < sections.length; i++) {
            String name = sections[i];
            LinearLayout entry = row();
            TextView symbol = label(symbols[i], 20, ACCENT);
            entry.addView(symbol, new LinearLayout.LayoutParams(dp(32), -2));
            entry.addView(label(navigationTitle(name), 17, Color.WHITE), new LinearLayout.LayoutParams(0, -2, 1));
            entry.addView(label("›", 22, MUTED));
            entry.setOnClickListener(view -> {
                tab = name.equals("Playlists") ? "Lists" : "Library";
                section = name;
                render();
            });
            add(content, entry, 44, 0);
        }
        if (tracks.isEmpty() || recent.isEmpty()) add(content, action("+  " + getString(R.string.add_music), getString(R.string.add_music), this::pickAudio), 46, 8);
    }

    private void showCoverGrid(LinearLayout content, List<MusicLibrary.Track> entries) {
        int count = entries.size();
        for (int first = 0; first < count; first += coverColumns) {
            LinearLayout cards = row();
            cards.setGravity(Gravity.TOP);
            for (int column = 0; column < coverColumns; column++) {
                int index = first + column;
                LinearLayout.LayoutParams cell = new LinearLayout.LayoutParams(0, -2, 1);
                if (column > 0) cell.leftMargin = dp(8);
                if (index >= count) {
                    cards.addView(new View(this), cell);
                    continue;
                }
                MusicLibrary.Track track = entries.get(index);
                LinearLayout card = column();
                Cover cover = new Cover(track == current ? artwork : null, discColor(track), null);
                card.addView(cover, new LinearLayout.LayoutParams(-1, -2));
                loadRecentArt(track, cover);
                TextView title = label(track.title(), 13, Color.WHITE);
                title.setSingleLine(true);
                title.setEllipsize(TextUtils.TruncateAt.END);
                add(card, title, -2, 5);
                card.setOnClickListener(view -> play(track));
                card.setOnLongClickListener(view -> {
                    PopupMenu options = new PopupMenu(this, view);
                    options.getMenu().add(favoriteLabel(track)).setOnMenuItemClickListener(item -> {
                        toggleFavorite(track);
                        return true;
                    });
                    options.show();
                    return true;
                });
                cards.addView(card, cell);
            }
            add(content, cards, -2, 8);
        }
    }

    private List<MusicLibrary.Track> tracksFor(List<String> ids) {
        Map<String, MusicLibrary.Track> lookup = new HashMap<>();
        for (MusicLibrary.Track track : tracks) lookup.put(track.id(), track);
        List<MusicLibrary.Track> result = new ArrayList<>();
        for (String id : ids) {
            MusicLibrary.Track track = lookup.get(id);
            if (track != null) result.add(track);
        }
        return result;
    }

    private String favoriteLabel(MusicLibrary.Track track) {
        return collections.isFavorite(track.id()) ? getString(R.string.favorite_remove) : getString(R.string.favorite_add);
    }

    private void toggleFavorite(MusicLibrary.Track track) {
        if (collections.toggleFavorite(track.id())) render();
        else tell(getString(R.string.favorites_save_error));
    }

    private void showPlaylists(LinearLayout content) {
        add(content, action("+ " + getString(R.string.new_playlist), getString(R.string.new_playlist), () -> editPlaylist(null)), 46, 8);
        for (MusicCollections.Playlist list : collections.playlists()) {
            List<MusicLibrary.Track> songs = tracksFor(list.trackIds());
            LinearLayout line = row();
            LinearLayout details = column();
            details.setGravity(Gravity.CENTER_VERTICAL);
            details.addView(label(list.name(), 18, Color.WHITE));
            details.addView(label(getString(R.string.song_count, songs.size()), 13, MUTED));
            boolean expanded = expandedPlaylists.contains(list.id());
            details.setContentDescription(getString(expanded ? R.string.playlist_collapse : R.string.playlist_expand, list.name()));
            details.setOnClickListener(view -> {
                if (!expandedPlaylists.remove(list.id())) expandedPlaylists.add(list.id());
                renderResults();
            });
            line.addView(details, new LinearLayout.LayoutParams(0, -1, 1));
            TextView arrow = label(expanded ? "⌃" : "⌄", 20, MUTED);
            arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            line.addView(arrow, square(24));
            TextView options = action("⋯", getString(R.string.options_named, list.name()), () -> {});
            options.setOnClickListener(view -> {
                PopupMenu menu = new PopupMenu(this, view);
                menu.getMenu().add(getString(R.string.edit_playlist)).setOnMenuItemClickListener(item -> {
                    editPlaylist(list); return true;
                });
                menu.getMenu().add(getString(R.string.delete_playlist)).setOnMenuItemClickListener(item -> {
                    new AlertDialog.Builder(this).setTitle(getString(R.string.delete_playlist_confirm))
                            .setMessage(getString(R.string.tracks_stay))
                            .setNegativeButton(android.R.string.cancel, null)
                            .setPositiveButton(getString(R.string.delete_playlist), (dialog, which) -> {
                                if (collections.deletePlaylist(list.id())) renderResults();
                                else tell(getString(R.string.playlist_delete_error));
                            }).show();
                    return true;
                });
                menu.show();
            });
            line.addView(options, square(44));
            add(content, line, 56, 4);
            if (expanded) {
                if (songs.isEmpty()) add(content, label(getString(R.string.playlist_empty), 14, MUTED), -2, 4);
                for (MusicLibrary.Track song : songs) {
                    addTrack(content, song, () -> playPlaylist(list, songs, song));
                }
            }
        }
    }

    // 곡 선택 순서를 저장하며 이름을 바꾸거나 곡을 제거할 때도 동일한 편집기를 사용한다.
    private void editPlaylist(MusicCollections.Playlist previous) {
        ScrollView scroll = new ScrollView(this);
        LinearLayout fields = column();
        fields.setPadding(dp(18), dp(8), dp(18), 0);
        scroll.addView(fields);
        EditText name = new EditText(this);
        name.setHint(getString(R.string.playlist_name));
        name.setSingleLine(true);
        List<String> selected = new ArrayList<>();
        if (previous != null) {
            name.setText(previous.name());
            selected.addAll(previous.trackIds());
        }
        fields.addView(name);
        if (tracks.isEmpty()) fields.addView(label(getString(R.string.import_to_add), 14, MUTED));
        for (MusicLibrary.Track track : tracks) {
            CheckBox check = new CheckBox(this);
            check.setText(track.title());
            check.setChecked(selected.contains(track.id()));
            check.setOnCheckedChangeListener((view, enabled) -> {
                if (enabled && !selected.contains(track.id())) selected.add(track.id());
                else if (!enabled) selected.remove(track.id());
            });
            fields.addView(check);
        }
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(previous == null ? getString(R.string.new_playlist) : getString(R.string.edit_playlist)).setView(scroll)
                .setNegativeButton(android.R.string.cancel, null).setPositiveButton(getString(R.string.save), null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            if (name.getText().toString().trim().isEmpty()) { name.setError(getString(R.string.playlist_name_required)); return; }
            if (!collections.savePlaylist(previous, name.getText().toString(), selected)) {
                tell(getString(R.string.playlist_save_error));
                return;
            }
            dialog.dismiss();
            renderResults();
        }));
        dialog.show();
    }

    private String gridName(int columns) { return columns + " × " + columns; }

    private void showLibrary(LinearLayout content) {
        LinearLayout choices = row();
        for (String choice : new String[]{"Songs", "Albums", "Artists"}) {
            TextView option = action(navigationTitle(choice), navigationTitle(choice), () -> { section = choice; render(); });
            if (section.equals(choice)) option.setTextColor(ACCENT);
            choices.addView(option, new LinearLayout.LayoutParams(0, dp(40), 1));
        }
        add(content, choices, 40, 10);
        if (section.equals("Songs")) {
            for (MusicLibrary.Track track : tracks) addTrack(content, track);
        } else {
            Map<String, List<MusicLibrary.Track>> grouped = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            for (MusicLibrary.Track track : tracks) {
                String value = section.equals("Albums") ? track.album() : track.artist();
                String group = value.isEmpty() ? (section.equals("Albums") ? getString(R.string.unknown_album) : getString(R.string.unknown_artist)) : value;
                grouped.computeIfAbsent(group, ignored -> new ArrayList<>()).add(track);
            }
            grouped.forEach((name, entries) -> {
                heading(content, name);
                for (MusicLibrary.Track track : entries) addTrack(content, track);
            });
        }
        if (tracks.isEmpty()) add(content, action("+ " + getString(R.string.add_music), getString(R.string.add_music), this::pickAudio), 46, 12);
    }

    private void addTrack(LinearLayout content, MusicLibrary.Track track) {
        addTrack(content, track, () -> play(track));
    }

    private void addTrack(LinearLayout content, MusicLibrary.Track track, Runnable playTrack) {
        LinearLayout line = row();
        TextView note = label("♪", 20, ACCENT);
        line.addView(note, new LinearLayout.LayoutParams(dp(34), -2));
        LinearLayout detail = column();
        detail.addView(label(track.title(), 16, Color.WHITE));
        detail.addView(label(track.artist().isEmpty() ? track.format() : track.artist(), 13, MUTED));
        line.addView(detail, new LinearLayout.LayoutParams(0, -2, 1));
        line.setOnClickListener(view -> playTrack.run());
        add(content, line, 54, 0);
    }

    // 미니 플레이어와 하단 탭은 화면을 전환해도 같은 위치에 둔다.
    private void showDock() {
        if (current != null) {
            LinearLayout bar = row();
            bar.setPadding(dp(8), 0, dp(5), 0);
            bar.setBackground(box(DOCK, 10));
            LinearLayout summary = row();
            summary.addView(new Cover(artwork, discColor(current), null, true), square(36));
            LinearLayout details = column();
            details.setPadding(dp(8), 0, 0, 0);
            details.addView(label(current.title(), 15, Color.WHITE));
            details.addView(label(current.format(), 12, MUTED));
            summary.addView(details, new LinearLayout.LayoutParams(0, -2, 1));
            summary.setContentDescription(getString(R.string.open_now_playing));
            summary.setOnClickListener(view -> { nowPlaying = true; render(); });
            bar.addView(summary, new LinearLayout.LayoutParams(0, -1, 1));
            miniButton = action("▶", getString(R.string.play), this::toggle);
            bar.addView(miniButton, square(44));
            TextView next = action("⏭", getString(R.string.next_track), player::seekToNextMediaItem);
            next.setEnabled(player.hasNextMediaItem());
            bar.addView(next, square(44));
            LinearLayout.LayoutParams margin = new LinearLayout.LayoutParams(-1, dp(54));
            margin.setMargins(dp(14), 0, dp(14), dp(3));
            root.addView(bar, margin);
        }
        LinearLayout tabs = row();
        String[] names = {"Home", "Library", "Lists", "EQ"};
        String[] symbols = {"⌂", "▥", "≡", "☷"};
        for (int i = 0; i < names.length; i++) {
            String name = names[i];
            TextView button = action(symbols[i] + "\n" + navigationTitle(name), navigationTitle(name), () -> {
                tab = name;
                query = "";
                if (name.equals("Library")) section = "Songs";
                render();
            });
            button.setTextSize(13);
            button.setTextColor(name.equals(tab) ? ACCENT : MUTED);
            button.setSelected(name.equals(tab));
            tabs.addView(button, new LinearLayout.LayoutParams(0, dp(49), 1));
        }
        root.addView(tabs);
    }

    private void showPlayer(LinearLayout content, int artworkSize) {
        LinearLayout header = row();
        header.addView(action("⌄", getString(R.string.close), () -> { nowPlaying = false; render(); }), square(44));
        TextView title = label(getString(R.string.now_playing), 15, MUTED);
        title.setGravity(Gravity.CENTER);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(new View(this), square(44));
        content.addView(header);
        content.addView(new Cover(artwork, discColor(current), current.title(), true), new LinearLayout.LayoutParams(-1, artworkSize));
        LinearLayout trackHeader = row();
        TextView trackTitle = label(current.title(), 23, Color.WHITE);
        trackTitle.setTypeface(null, Typeface.BOLD);
        trackHeader.addView(trackTitle, new LinearLayout.LayoutParams(0, -2, 1));
        MusicLibrary.Track shownTrack = current;
        TextView favorite = action(collections.isFavorite(shownTrack.id()) ? "♥" : "♡",
                favoriteLabel(shownTrack), () -> toggleFavorite(shownTrack));
        favorite.setTextColor(ACCENT);
        trackHeader.addView(favorite, square(44));
        add(content, trackHeader, -2, 8);
        String credits = String.join(" · ", current.artist(), current.album()).replaceAll("^ · | · $", "");
        if (!credits.isEmpty()) add(content, label(credits, 15, MUTED), -2, 4);
        if (!current.format().isEmpty()) add(content, label(current.format(), 15, ACCENT), -2, 4);
        waveformView = new WaveformView();
        waveformView.setVisibility(waveform.length == 0 ? View.GONE : View.VISIBLE);
        add(content, waveformView, 48, 12);
        seek = new SeekBar(this);
        seek.setContentDescription(getString(R.string.playback_position));
        seek.setMax(1000);
        seek.setProgressTintList(android.content.res.ColorStateList.valueOf(ACCENT));
        seek.setThumbTintList(android.content.res.ColorStateList.valueOf(ACCENT));
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int value, boolean touch) {
                if (touch && player.getDuration() > 0) elapsed.setText(time(player.getDuration() * value / 1000));
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { dragging = true; }
            @Override public void onStopTrackingTouch(SeekBar bar) {
                if (player.getDuration() > 0) player.seekTo(player.getDuration() * bar.getProgress() / 1000);
                dragging = false;
            }
        });
        add(content, seek, 38, 10);
        LinearLayout times = row();
        elapsed = label("0:00", 13, MUTED);
        duration = label("0:00", 13, MUTED);
        times.addView(elapsed, new LinearLayout.LayoutParams(0, -2, 1));
        times.addView(duration);
        content.addView(times);
        LinearLayout controls = row();
        TextView shuffle = action("⤨", getString(R.string.shuffle), () -> {
            player.setShuffleModeEnabled(!player.getShuffleModeEnabled()); render();
        });
        shuffle.setTextColor(player.getShuffleModeEnabled() ? ACCENT : MUTED);
        control(controls, shuffle);
        TextView previous = action("⏮", getString(R.string.previous_track), player::seekToPreviousMediaItem);
        previous.setEnabled(player.hasPreviousMediaItem());
        control(controls, previous);
        playbackButton = action("▶", getString(R.string.play), this::toggle);
        playbackButton.setTextColor(Color.BLACK);
        playbackButton.setBackground(box(ACCENT, 34));
        controls.addView(playbackButton, square(64));
        TextView next = action("⏭", getString(R.string.next_track), player::seekToNextMediaItem);
        next.setEnabled(player.hasNextMediaItem());
        control(controls, next);
        TextView repeat = action("↻", getString(R.string.repeat_track), () -> {
            player.setRepeatMode(player.getRepeatMode() == Player.REPEAT_MODE_ONE
                    ? Player.REPEAT_MODE_OFF : Player.REPEAT_MODE_ONE); render();
        });
        repeat.setTextColor(player.getRepeatMode() == Player.REPEAT_MODE_ONE ? ACCENT : MUTED);
        control(controls, repeat);
        add(content, controls, 70, 15);
    }

    private void control(LinearLayout row, TextView button) {
        if (!button.isEnabled()) button.setAlpha(0.4f);
        row.addView(button, new LinearLayout.LayoutParams(0, dp(48), 1));
    }

    private void toggle() {
        if (player.isPlaying()) { player.pause(); return; }
        if (player.getPlaybackState() == Player.STATE_ENDED) player.seekTo(0);
        player.play();
    }

    // 재생 엔진 상태와 버튼, 재생 시간을 맞춘다. 슬라이더를 끄는 동안은 위치를 덮어쓰지 않는다.
    private void syncPlayback() {
        if (player == null) return;
        boolean playing = player.isPlaying();
        if (coverSpinning != playing) {
            long now = SystemClock.uptimeMillis();
            if (playing) spinStarted = now;
            else spinElapsed += now - spinStarted;
            coverSpinning = playing;
            if (playerCover != null) playerCover.invalidate();
        }
        for (TextView button : new TextView[]{miniButton, playbackButton}) {
            if (button == null) continue;
            button.setText(player.isPlaying() ? "Ⅱ" : "▶");
            button.setContentDescription(player.isPlaying() ? getString(R.string.pause) : getString(R.string.play));
        }
        if (seek == null || dragging) return;
        long total = Math.max(0, player.getDuration());
        long position = Math.max(0, player.getCurrentPosition());
        if (waveformView != null) waveformView.setProgress(total > 0 ? (float) position / total : 0);
        seek.setEnabled(total > 0);
        seek.setProgress(total > 0 ? (int) Math.min(1000, position * 1000 / total) : 0);
        elapsed.setText(time(position));
        duration.setText(time(total));
    }

    @Override public void onBackPressed() {
        if (nowPlaying) { nowPlaying = false; render(); }
        else if (!tab.equals("Home")) { tab = "Home"; query = ""; render(); }
        else super.onBackPressed();
    }

    @Override protected void onDestroy() {
        handler.removeCallbacks(tick);
        if (controllerFuture != null) MediaController.releaseFuture(controllerFuture);
        if (waveformJob != null) waveformJob.cancel(true);
        waveformWorker.shutdownNow();
        io.shutdown();
        super.onDestroy();
    }

    // 탭과 분류의 내부 ID는 기기 언어가 바뀌어도 동일하다.
    private String navigationTitle(String id) {
        return getString(switch (id) {
            case "Home" -> R.string.home;
            case "Library" -> R.string.library;
            case "Lists" -> R.string.lists;
            case "EQ" -> R.string.eq;
            case "Songs" -> R.string.songs;
            case "Albums" -> R.string.albums;
            case "Artists" -> R.string.artists;
            case "Playlists" -> R.string.playlists;
            default -> throw new IllegalArgumentException(id);
        });
    }

    private void tell(String message) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); }
    private int dp(int size) { return Math.round(size * getResources().getDisplayMetrics().density); }
    private static String time(long millis) {
        long seconds = millis / 1000;
        return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
    }
    private GradientDrawable box(int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }
    private LinearLayout column() {
        LinearLayout view = new LinearLayout(this);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }
    private LinearLayout row() {
        LinearLayout view = new LinearLayout(this);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }
    private LinearLayout.LayoutParams square(int size) { return new LinearLayout.LayoutParams(dp(size), dp(size)); }
    private void add(LinearLayout parent, View view, int height, int gap) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, height < 0 ? height : dp(height));
        params.topMargin = dp(gap);
        parent.addView(view, params);
    }
    private TextView label(String text, int size, int color) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }
    private TextView action(String text, String description, Runnable click) {
        TextView view = label(text, 20, Color.WHITE);
        view.setGravity(Gravity.CENTER);
        view.setContentDescription(description);
        view.setOnClickListener(ignored -> click.run());
        view.setFocusable(true);
        return view;
    }
    private void heading(LinearLayout parent, String title) {
        TextView view = label(title, 23, Color.WHITE);
        view.setTypeface(null, Typeface.BOLD);
        if (android.os.Build.VERSION.SDK_INT >= 28) view.setAccessibilityHeading(true);
        add(parent, view, -2, 14);
    }

    // 곡이 바뀌면 이전 분석을 취소하고, 결과는 현재 재생 화면에만 적용한다.
    private void loadWaveform(MusicLibrary.Track track) {
        if (waveformJob != null) waveformJob.cancel(true);
        if (library == null) return;
        waveformJob = waveformWorker.submit(() -> {
            float[] peaks = Waveform.read(library.file(track));
            if (Thread.currentThread().isInterrupted()) return;
            runOnUiThread(() -> {
                if (isDestroyed() || current != track) return;
                waveform = peaks;
                if (waveformView != null) {
                    waveformView.setVisibility(peaks.length == 0 ? View.GONE : View.VISIBLE);
                    waveformView.invalidate();
                }
            });
        });
    }

    private final class WaveformView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float progress;

        WaveformView() {
            super(MainActivity.this);
            setContentDescription(getContext().getString(R.string.waveform));
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        }

        void setProgress(float value) {
            if (Math.abs(progress - value) < 0.002f) return;
            progress = value;
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            if (waveform.length == 0) return;
            float step = (float) getWidth() / waveform.length;
            float width = step * 0.55f;
            for (int i = 0; i < waveform.length; i++) {
                paint.setColor(i + 1 <= progress * waveform.length ? ACCENT : 0xff414146);
                float height = Math.max(dp(3), getHeight() * waveform[i]);
                float left = i * step;
                canvas.drawRoundRect(left, getHeight() - height, left + width, getHeight(), width / 2, width / 2, paint);
            }
        }
    }

    private int blendWithWhite(int color) {
        return Color.rgb((Color.red(color) * 3 + 255) / 4,
                (Color.green(color) * 3 + 255) / 4, (Color.blue(color) * 3 + 255) / 4);
    }

    private final class Cover extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private Bitmap image;
        private final int color;
        private final String title;
        private final boolean rotates;

        Cover(Bitmap image, int color, String title) {
            this(image, color, title, false);
        }

        Cover(Bitmap image, int color, String title, boolean rotates) {
            super(MainActivity.this);
            this.image = image;
            this.color = color;
            this.title = title;
            this.rotates = rotates;
            if (rotates) playerCover = this;
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            if (title == null) {
                setBackground(box(color, 9));
                setClipToOutline(true);
            }
        }

        void showImage(Bitmap bitmap) {
            image = bitmap;
            invalidate();
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            super.onMeasure(widthSpec, heightSpec);
            if (MeasureSpec.getMode(heightSpec) != MeasureSpec.EXACTLY) {
                setMeasuredDimension(getMeasuredWidth(), resolveSize(getMeasuredWidth(), heightSpec));
            }
        }

        @Override protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight(), side = Math.min(w, h);
            // 커버 틀은 고정하고 사진 또는 바이닐만 재생 상태에 맞춰 회전한다.
            boolean animate = rotates && ValueAnimator.areAnimatorsEnabled();
            long played = spinElapsed + (coverSpinning ? SystemClock.uptimeMillis() - spinStarted : 0);
            float angle = animate ? (played % 3000) * (360f / 3000) : 0;
            if (animate && coverSpinning && isShown()) postInvalidateOnAnimation();
            if (image != null) {
                float scale = Math.max(w / image.getWidth(), h / image.getHeight());
                canvas.save();
                canvas.clipRect(0, 0, w, h);
                paint.setColor(color);
                canvas.drawRect(0, 0, w, h, paint);
                canvas.rotate(angle, w / 2, h / 2);
                canvas.translate((w - image.getWidth() * scale) / 2, (h - image.getHeight() * scale) / 2);
                canvas.scale(scale, scale);
                canvas.drawBitmap(image, 0, 0, paint);
                canvas.restore();
                if (rotates) drawRimMarkers(canvas, w / 2, h / 2, side * 0.42f, side, angle);
                return;
            }
            if (title != null) {
                paint.setShader(new android.graphics.LinearGradient(0, 0, w, h, color, 0xff1c1c1c, android.graphics.Shader.TileMode.CLAMP));
                canvas.drawRect(0, 0, w, h, paint);
                paint.setShader(null);
            }
            float x = w / 2, y = h * (title == null ? 0.5f : 0.45f);
            canvas.save();
            canvas.rotate(angle, x, y);
            paint.setColor(0xff171717);
            canvas.drawCircle(x, y, side * 0.35f, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(0.5f, side * 0.003f));
            paint.setColor(0xff505050);
            for (int i = 0; i < 9; i++) canvas.drawCircle(x, y, side * (0.13f + i * 0.025f), paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(title == null ? color : blendWithWhite(color));
            canvas.drawCircle(x, y, side * 0.10f, paint);
            paint.setColor(0xff1b1b1b);
            canvas.drawCircle(x, y, side * 0.015f, paint);
            canvas.restore();
            if (rotates) drawRimMarkers(canvas, x, y, side * 0.32f, side, angle);
            if (title != null) {
                String upper = title.toUpperCase(Locale.ROOT);
                paint.setTextSize(side * 0.046f);
                float width = paint.measureText(upper);
                if (width > w * 0.86f) paint.setTextSize(paint.getTextSize() * w * 0.86f / width);
                paint.setTextAlign(Paint.Align.CENTER);
                paint.setColor(0xffe6e6e6);
                canvas.drawText(upper, x, h * 0.90f, paint);
            }
        }
        // 비대칭 호 두 개를 바깥쪽에 그려 작은 커버에서도 회전 방향이 보이게 한다.
        private void drawRimMarkers(Canvas canvas, float x, float y, float radius, float side, float angle) {
            float width = side * 0.052f;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(width * 1.5f);
            paint.setColor(0xff171717);
            canvas.drawArc(x - radius, y - radius, x + radius, y + radius, angle - 80, 70, false, paint);
            canvas.drawArc(x - radius, y - radius, x + radius, y + radius, angle + 126, 15, false, paint);
            paint.setStrokeWidth(width);
            paint.setColor(0xffffaa61);
            canvas.drawArc(x - radius, y - radius, x + radius, y + radius, angle - 80, 70, false, paint);
            paint.setColor(0xffffedc5);
            canvas.drawArc(x - radius, y - radius, x + radius, y + radius, angle + 126, 15, false, paint);
            paint.setStrokeCap(Paint.Cap.BUTT);
            paint.setStyle(Paint.Style.FILL);
        }

    }
}
