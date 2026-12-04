package com.joonsco.onummini;

import android.app.Activity;
import android.content.Intent;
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
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final int BACKGROUND = 0xff1b1c1e, SURFACE = 0xff28292e, DOCK = 0xff303035;
    private static final int ACCENT = 0xffff913b, MUTED = 0xffb5b5b8;
    private static final int PICK_AUDIO = 1;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<MusicLibrary.Track> recent = new ArrayList<>();
    private final int[] palette = {0xffa36e45, 0xff395061, 0xff514e49, 0xff784438};

    private ExoPlayer player;
    private MusicLibrary library;
    private List<MusicLibrary.Track> tracks = new ArrayList<>();
    private MusicLibrary.Track current;
    private Bitmap artwork;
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
        player = new ExoPlayer.Builder(this).build();
        player.setAudioAttributes(new AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true);
        player.setHandleAudioBecomingNoisy(true);
        player.addListener(new Player.Listener() {
            @Override public void onMediaItemTransition(MediaItem item, int reason) {
                if (item == null) return;
                for (MusicLibrary.Track track : tracks) {
                    if (track.id().equals(item.mediaId)) {
                        current = track;
                        recent.remove(track);
                        recent.add(0, track);
                        artwork = null;
                        loadArt(track);
                        render();
                        break;
                    }
                }
            }

            @Override public void onPlayerError(PlaybackException failure) {
                tell("Playback failed: " + failure.getErrorCodeName());
            }
        });
        render();
        io.execute(() -> {
            try {
                MusicLibrary opened = new MusicLibrary(this);
                List<MusicLibrary.Track> saved = opened.snapshot();
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    library = opened;
                    tracks = saved;
                    render();
                });
            } catch (Exception failure) {
                runOnUiThread(() -> tell("Could not open library"));
            }
        });
        handler.post(tick);
    }

    private void pickAudio() {
        if (library == null || importing) return;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("audio/*");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(intent, PICK_AUDIO);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != PICK_AUDIO || result != RESULT_OK || data == null) return;
        List<Uri> uris = new ArrayList<>();
        if (data.getClipData() != null) {
            for (int i = 0; i < data.getClipData().getItemCount(); i++) {
                uris.add(data.getClipData().getItemAt(i).getUri());
            }
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        importTracks(uris, false);
    }

    // 파일 복사와 메타데이터 읽기는 작업 스레드에서 수행한다.
    private void importTracks(List<Uri> uris, boolean sample) {
        if (library == null || importing || (!sample && uris.isEmpty())) return;
        importing = true;
        tell("Importing audio…");
        io.execute(() -> {
            List<String> failures = new ArrayList<>();
            if (sample) {
                try { library.importSample(); }
                catch (Exception error) { failures.add("test audio"); }
            } else {
                for (Uri uri : uris) {
                    try { library.importUri(uri); }
                    catch (Exception error) { failures.add(error.getLocalizedMessage() == null ? "audio file" : error.getLocalizedMessage()); }
                }
            }
            List<MusicLibrary.Track> imported = library.snapshot();
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                tracks = imported;
                importing = false;
                if (!failures.isEmpty()) tell("Could not import: " + String.join(", ", failures));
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

    // 보관함 순서로 재생 목록을 구성하고 선택한 곡부터 시작한다.
    private void play(MusicLibrary.Track track) {
        if (library == null) return;
        List<MediaItem> items = new ArrayList<>();
        for (MusicLibrary.Track entry : tracks) {
            items.add(new MediaItem.Builder().setMediaId(entry.id()).setUri(Uri.fromFile(library.file(entry))).build());
        }
        int index = tracks.indexOf(track);
        if (index < 0) return;
        player.setMediaItems(items, index, 0);
        player.prepare();
        player.play();
    }

    private void loadArt(MusicLibrary.Track track) {
        if (library == null) return;
        io.execute(() -> {
            Bitmap decoded = null;
            MediaMetadataRetriever reader = new MediaMetadataRetriever();
            try {
                reader.setDataSource(library.file(track).getAbsolutePath());
                byte[] raw = reader.getEmbeddedPicture();
                if (raw != null) {
                    BitmapFactory.Options size = new BitmapFactory.Options();
                    size.inJustDecodeBounds = true;
                    BitmapFactory.decodeByteArray(raw, 0, raw.length, size);
                    size.inSampleSize = Math.max(1, Math.max(size.outWidth, size.outHeight) / 800);
                    size.inJustDecodeBounds = false;
                    decoded = BitmapFactory.decodeByteArray(raw, 0, raw.length, size);
                }
            } catch (Exception ignored) {
                // 커버를 읽을 수 없으면 바이닐 그래픽을 표시한다.
            } finally {
                try { reader.release(); } catch (Exception ignored) { }
            }
            Bitmap result = decoded;
            runOnUiThread(() -> {
                if (!isDestroyed() && current == track && result != null) {
                    artwork = result;
                    render();
                }
            });
        });
    }

    private void render() {
        seek = null;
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
        TextView brand = label(tab.equals("Home") ? "OnUm" : tab, 31, tab.equals("Home") ? ACCENT : Color.WHITE);
        brand.setTypeface(null, Typeface.BOLD);
        header.addView(brand);
        if (tab.equals("Home")) {
            TextView mini = label(" mini", 17, MUTED);
            header.addView(mini);
        }
        header.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        TextView menu = action("⚙", "Music options", () -> {});
        menu.setOnClickListener(view -> {
            PopupMenu options = new PopupMenu(this, view);
            options.getMenu().add("Add music from Files").setOnMenuItemClickListener(item -> { pickAudio(); return true; });
            if ((getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
                options.getMenu().add("Add test audio").setOnMenuItemClickListener(item -> {
                    importTracks(java.util.Collections.emptyList(), true);
                    return true;
                });
            }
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
        field.setHint("Search music");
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
            if (!any) add(results, label("No matching tracks", 16, MUTED), -2, 16);
            return;
        }
        switch (tab) {
            case "Home" -> showHome(results);
            case "Library" -> showLibrary(results);
            case "Lists" -> add(results, label("Playlist editing is not available in this build.", 16, MUTED), -2, 16);
            case "EQ" -> add(results, label("Audio equalization is not available in this build.", 16, MUTED), -2, 16);
            default -> { }
        }
    }

    // 최근 재생 카드를 두 열로 배치하고 보관함 분류를 아래에 표시한다.
    private void showHome(LinearLayout content) {
        if (!recent.isEmpty()) {
            heading(content, "Recently Played");
            int count = Math.min(4, recent.size());
            for (int first = 0; first < count; first += 2) {
                LinearLayout cards = row();
                int width = (getResources().getDisplayMetrics().widthPixels - dp(42)) / 2;
                for (int i = first; i < Math.min(first + 2, count); i++) {
                    MusicLibrary.Track track = recent.get(i);
                    LinearLayout card = column();
                    card.setPadding(dp(3), 0, dp(3), 0);
                    card.addView(new Cover(track == current ? artwork : null, palette[i], null),
                            new LinearLayout.LayoutParams(-1, width));
                    add(card, label(track.title(), 15, Color.WHITE), -2, 6);
                    card.setOnClickListener(view -> play(track));
                    cards.addView(card, new LinearLayout.LayoutParams(0, -2, 1));
                }
                if (cards.getChildCount() == 1) cards.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
                add(content, cards, -2, 10);
            }
        }
        heading(content, "Library");
        String[] sections = {"Songs", "Albums", "Artists", "Playlists"};
        String[] symbols = {"♪", "◉", "♟", "≡"};
        for (int i = 0; i < sections.length; i++) {
            String name = sections[i];
            LinearLayout entry = row();
            TextView symbol = label(symbols[i], 20, ACCENT);
            entry.addView(symbol, new LinearLayout.LayoutParams(dp(32), -2));
            entry.addView(label(name, 17, Color.WHITE), new LinearLayout.LayoutParams(0, -2, 1));
            entry.addView(label("›", 22, MUTED));
            entry.setOnClickListener(view -> {
                tab = name.equals("Playlists") ? "Lists" : "Library";
                section = name;
                render();
            });
            add(content, entry, 44, 0);
        }
        if (tracks.isEmpty() || recent.isEmpty()) add(content, action("+  Add music", "Add music", this::pickAudio), 46, 8);
    }

    private void showLibrary(LinearLayout content) {
        LinearLayout choices = row();
        for (String choice : new String[]{"Songs", "Albums", "Artists"}) {
            TextView option = action(choice, choice, () -> { section = choice; render(); });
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
                String group = value.isEmpty() ? (section.equals("Albums") ? "Unknown album" : "Unknown artist") : value;
                grouped.computeIfAbsent(group, ignored -> new ArrayList<>()).add(track);
            }
            grouped.forEach((name, entries) -> {
                heading(content, name);
                for (MusicLibrary.Track track : entries) addTrack(content, track);
            });
        }
        if (tracks.isEmpty()) add(content, action("+ Add music", "Add music", this::pickAudio), 46, 12);
    }

    private void addTrack(LinearLayout content, MusicLibrary.Track track) {
        LinearLayout line = row();
        TextView note = label("♪", 20, ACCENT);
        line.addView(note, new LinearLayout.LayoutParams(dp(34), -2));
        LinearLayout detail = column();
        detail.addView(label(track.title(), 16, Color.WHITE));
        detail.addView(label(track.artist().isEmpty() ? track.format() : track.artist(), 13, MUTED));
        line.addView(detail, new LinearLayout.LayoutParams(0, -2, 1));
        line.setOnClickListener(view -> play(track));
        add(content, line, 54, 0);
    }

    // 미니 플레이어와 하단 탭은 화면을 전환해도 같은 위치에 둔다.
    private void showDock() {
        if (current != null) {
            LinearLayout bar = row();
            bar.setPadding(dp(8), 0, dp(5), 0);
            bar.setBackground(box(DOCK, 10));
            LinearLayout summary = row();
            summary.addView(new Cover(artwork, palette[0], null), square(36));
            LinearLayout details = column();
            details.setPadding(dp(8), 0, 0, 0);
            details.addView(label(current.title(), 15, Color.WHITE));
            details.addView(label(current.format(), 12, MUTED));
            summary.addView(details, new LinearLayout.LayoutParams(0, -2, 1));
            summary.setContentDescription("Open now playing");
            summary.setOnClickListener(view -> { nowPlaying = true; render(); });
            bar.addView(summary, new LinearLayout.LayoutParams(0, -1, 1));
            miniButton = action("▶", "Play", this::toggle);
            bar.addView(miniButton, square(44));
            TextView next = action("⏭", "Next track", player::seekToNextMediaItem);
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
            TextView button = action(symbols[i] + "\n" + name, name, () -> {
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
        header.addView(action("⌄", "Close", () -> { nowPlaying = false; render(); }), square(44));
        TextView title = label("NOW PLAYING", 15, MUTED);
        title.setGravity(Gravity.CENTER);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(new View(this), square(44));
        content.addView(header);
        content.addView(new Cover(artwork, palette[0], current.title()), new LinearLayout.LayoutParams(-1, artworkSize));
        heading(content, current.title());
        String credits = String.join(" · ", current.artist(), current.album()).replaceAll("^ · | · $", "");
        if (!credits.isEmpty()) add(content, label(credits, 15, MUTED), -2, 4);
        if (!current.format().isEmpty()) add(content, label(current.format(), 15, ACCENT), -2, 4);
        seek = new SeekBar(this);
        seek.setContentDescription("Playback position");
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
        TextView shuffle = action("⤨", "Shuffle", () -> {
            player.setShuffleModeEnabled(!player.getShuffleModeEnabled()); render();
        });
        shuffle.setTextColor(player.getShuffleModeEnabled() ? ACCENT : MUTED);
        control(controls, shuffle);
        TextView previous = action("⏮", "Previous track", player::seekToPreviousMediaItem);
        previous.setEnabled(player.hasPreviousMediaItem());
        control(controls, previous);
        playbackButton = action("▶", "Play", this::toggle);
        playbackButton.setTextColor(Color.BLACK);
        playbackButton.setBackground(box(ACCENT, 34));
        controls.addView(playbackButton, square(64));
        TextView next = action("⏭", "Next track", player::seekToNextMediaItem);
        next.setEnabled(player.hasNextMediaItem());
        control(controls, next);
        TextView repeat = action("↻", "Repeat track", () -> {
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
        for (TextView button : new TextView[]{miniButton, playbackButton}) {
            if (button == null) continue;
            button.setText(player.isPlaying() ? "Ⅱ" : "▶");
            button.setContentDescription(player.isPlaying() ? "Pause" : "Play");
        }
        if (seek == null || dragging) return;
        long total = Math.max(0, player.getDuration());
        long position = Math.max(0, player.getCurrentPosition());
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

    @Override protected void onStop() {
        if (player != null) player.pause();
        super.onStop();
    }

    @Override protected void onDestroy() {
        handler.removeCallbacks(tick);
        if (player != null) player.release();
        io.shutdown();
        super.onDestroy();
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

    private final class Cover extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Bitmap image;
        private final int color;
        private final String title;

        Cover(Bitmap image, int color, String title) {
            super(MainActivity.this);
            this.image = image;
            this.color = color;
            this.title = title;
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            if (title == null) {
                setBackground(box(color, 9));
                setClipToOutline(true);
            }
        }

        @Override protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight(), side = Math.min(w, h);
            if (image != null) {
                float scale = Math.max(w / image.getWidth(), h / image.getHeight());
                canvas.save();
                canvas.translate((w - image.getWidth() * scale) / 2, (h - image.getHeight() * scale) / 2);
                canvas.scale(scale, scale);
                canvas.drawBitmap(image, 0, 0, paint);
                canvas.restore();
                return;
            }
            if (title != null) {
                paint.setShader(new android.graphics.LinearGradient(0, 0, w, h, 0xffcc9d66, 0xff38261d, android.graphics.Shader.TileMode.CLAMP));
                canvas.drawRect(0, 0, w, h, paint);
                paint.setShader(null);
            }
            float x = w / 2, y = h * (title == null ? 0.5f : 0.45f);
            paint.setColor(0xff171717);
            canvas.drawCircle(x, y, side * 0.35f, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(0.5f, side * 0.003f));
            paint.setColor(0xff505050);
            for (int i = 0; i < 9; i++) canvas.drawCircle(x, y, side * (0.13f + i * 0.025f), paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(title == null ? color : 0xffe9ac70);
            canvas.drawCircle(x, y, side * 0.10f, paint);
            paint.setColor(0xff1b1b1b);
            canvas.drawCircle(x, y, side * 0.015f, paint);
            if (title != null) {
                String upper = title.toUpperCase(Locale.ROOT);
                paint.setTextSize(side * 0.046f);
                float width = paint.measureText(upper);
                if (width > w * 0.86f) paint.setTextSize(paint.getTextSize() * w * 0.86f / width);
                paint.setTextAlign(Paint.Align.CENTER);
                paint.setColor(0xfff1c8a1);
                canvas.drawText(upper, x, h * 0.90f, paint);
            }
        }
    }
}
