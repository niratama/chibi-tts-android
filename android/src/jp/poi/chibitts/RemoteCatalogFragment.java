package jp.poi.chibitts;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Fragment;
import android.content.Context;
import android.graphics.Typeface;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Browse, preview, and download voices from limura/NovelSpeaker-VoiceCatalog.
 */
@SuppressWarnings("deprecation")
public class RemoteCatalogFragment extends Fragment {
    private static final int FILTER_ALL = 0;
    private static final int FILTER_FEMALE = 1;
    private static final int FILTER_MALE = 2;

    private final ExecutorService netExec = Executors.newSingleThreadExecutor();
    private final ExecutorService previewExec = Executors.newSingleThreadExecutor();

    private final List<RemoteVoiceCatalog.RemoteVoice> allVoices = new ArrayList<>();
    private final List<RemoteVoiceCatalog.RemoteVoice> filteredVoices = new ArrayList<>();
    private Set<String> installedVoiceIds = new HashSet<>();

    private int filterMode = FILTER_ALL;
    private String searchQuery = "";

    private String playingId = null;
    private String loadingPreviewId = null;
    private String downloadingId = null;
    private int downloadPercent = -1;
    private MediaPlayer mediaPlayer = null;

    private TextView statusView;
    private ProgressBar loadingBar;
    private Button btnAll;
    private Button btnFemale;
    private Button btnMale;
    private VoiceAdapter adapter;

    @Override
    public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        Context ctx = getActivity();
        float d = ctx.getResources().getDisplayMetrics().density;
        int pad = Math.round(8 * d);

        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        EditText searchBox = new EditText(ctx);
        searchBox.setHint("声を検索（例: ナレーター、子供、上司）");
        searchBox.setSingleLine(true);
        searchBox.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                searchQuery = s == null ? "" : s.toString().trim().toLowerCase(Locale.ROOT);
                applyFilter();
            }
        });
        root.addView(searchBox, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout filterRow = new LinearLayout(ctx);
        filterRow.setOrientation(LinearLayout.HORIZONTAL);
        btnAll = makeFilterButton(ctx, "すべて", FILTER_ALL);
        btnFemale = makeFilterButton(ctx, "女性", FILTER_FEMALE);
        btnMale = makeFilterButton(ctx, "男性", FILTER_MALE);
        LinearLayout.LayoutParams fp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        filterRow.addView(btnAll, fp);
        filterRow.addView(btnFemale, fp);
        filterRow.addView(btnMale, fp);
        root.addView(filterRow, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout statusRow = new LinearLayout(ctx);
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        statusRow.setPadding(0, Math.round(4 * d), 0, Math.round(4 * d));

        loadingBar = new ProgressBar(ctx, null, android.R.attr.progressBarStyleSmall);
        loadingBar.setVisibility(View.VISIBLE);
        statusRow.addView(loadingBar);

        statusView = new TextView(ctx);
        statusView.setText("カタログを取得中...");
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        statusView.setPadding(Math.round(6 * d), 0, 0, 0);
        statusRow.addView(statusView, new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button btnReload = new Button(ctx, null, android.R.attr.buttonStyleSmall);
        btnReload.setText("再読込");
        btnReload.setOnClickListener(v -> loadCatalog());
        statusRow.addView(btnReload);

        root.addView(statusRow, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ListView listView = new ListView(ctx);
        adapter = new VoiceAdapter(ctx);
        listView.setAdapter(adapter);
        listView.setOnItemClickListener((parent, view, position, id) -> {
            if (position >= 0 && position < filteredVoices.size()) {
                confirmAndDownload(filteredVoices.get(position));
            }
        });
        root.addView(listView, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        updateFilterButtons();
        loadCatalog();
        return root;
    }

    private Button makeFilterButton(Context ctx, String label, int mode) {
        Button b = new Button(ctx, null, android.R.attr.buttonStyleSmall);
        b.setText(label);
        b.setOnClickListener(v -> {
            filterMode = mode;
            updateFilterButtons();
            applyFilter();
        });
        return b;
    }

    private void updateFilterButtons() {
        if (btnAll == null) return;
        btnAll.setTypeface(null, filterMode == FILTER_ALL ? Typeface.BOLD : Typeface.NORMAL);
        btnFemale.setTypeface(null, filterMode == FILTER_FEMALE ? Typeface.BOLD : Typeface.NORMAL);
        btnMale.setTypeface(null, filterMode == FILTER_MALE ? Typeface.BOLD : Typeface.NORMAL);
        btnAll.setAlpha(filterMode == FILTER_ALL ? 1.0f : 0.6f);
        btnFemale.setAlpha(filterMode == FILTER_FEMALE ? 1.0f : 0.6f);
        btnMale.setAlpha(filterMode == FILTER_MALE ? 1.0f : 0.6f);
    }

    private void loadCatalog() {
        Activity act = getActivity();
        if (act == null) return;
        loadingBar.setVisibility(View.VISIBLE);
        statusView.setText("GitHub からカタログを取得中...");
        netExec.execute(() -> {
            try {
                List<RemoteVoiceCatalog.RemoteVoice> fetched = RemoteVoiceCatalog.fetchCatalog();
                Set<String> installed = RemoteVoiceCatalog.collectInstalledVoiceIds(act);
                act.runOnUiThread(() -> {
                    if (!isAdded()) return;
                    allVoices.clear();
                    allVoices.addAll(fetched);
                    installedVoiceIds = installed;
                    loadingBar.setVisibility(View.GONE);
                    applyFilter();
                });
            } catch (Exception e) {
                act.runOnUiThread(() -> {
                    if (!isAdded()) return;
                    loadingBar.setVisibility(View.GONE);
                    statusView.setText("取得失敗: " + e.getMessage());
                    Toast.makeText(act, "カタログの取得に失敗しました: " + e.getMessage(), Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private void applyFilter() {
        filteredVoices.clear();
        for (RemoteVoiceCatalog.RemoteVoice rv : allVoices) {
            if (filterMode == FILTER_FEMALE && !rv.name.startsWith("女性")) continue;
            if (filterMode == FILTER_MALE && !rv.name.startsWith("男性")) continue;
            if (!searchQuery.isEmpty() && !rv.name.toLowerCase(Locale.ROOT).contains(searchQuery)) continue;
            filteredVoices.add(rv);
        }
        if (statusView != null && loadingBar.getVisibility() != View.VISIBLE) {
            statusView.setText("NovelSpeaker-VoiceCatalog: " + filteredVoices.size() + " / " + allVoices.size() + " 声");
        }
        if (adapter != null) {
            adapter.notifyDataSetChanged();
        }
    }

    private void togglePreview(RemoteVoiceCatalog.RemoteVoice rv) {
        Activity act = getActivity();
        if (act == null) return;

        if (rv.id.equals(playingId)) {
            stopPreview();
            return;
        }
        stopPreview();
        loadingPreviewId = rv.id;
        adapter.notifyDataSetChanged();

        previewExec.execute(() -> {
            try {
                File wav = RemoteVoiceCatalog.getOrDownloadPreviewWav(act, rv);
                act.runOnUiThread(() -> {
                    if (!isAdded() || !rv.id.equals(loadingPreviewId)) return;
                    loadingPreviewId = null;
                    playWavFile(rv.id, wav);
                });
            } catch (Exception e) {
                act.runOnUiThread(() -> {
                    if (!isAdded()) return;
                    if (rv.id.equals(loadingPreviewId)) {
                        loadingPreviewId = null;
                        adapter.notifyDataSetChanged();
                    }
                    Toast.makeText(act, "試聴の取得に失敗: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    private void playWavFile(String voiceId, File wav) {
        Activity act = getActivity();
        if (act == null) return;
        stopPreview();
        try {
            MediaPlayer mp = new MediaPlayer();
            mp.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build());
            mp.setDataSource(wav.getAbsolutePath());
            mp.setOnCompletionListener(p -> stopPreview());
            mp.setOnErrorListener((p, what, extra) -> {
                stopPreview();
                Toast.makeText(act, "試聴の再生に失敗しました", Toast.LENGTH_SHORT).show();
                return true;
            });
            mp.prepare();
            mp.start();
            mediaPlayer = mp;
            playingId = voiceId;
            adapter.notifyDataSetChanged();
        } catch (Exception e) {
            stopPreview();
            Toast.makeText(act, "試聴の再生に失敗: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void stopPreview() {
        loadingPreviewId = null;
        playingId = null;
        if (mediaPlayer != null) {
            try {
                if (mediaPlayer.isPlaying()) {
                    mediaPlayer.stop();
                }
            } catch (Exception ignored) {
            }
            try {
                mediaPlayer.release();
            } catch (Exception ignored) {
            }
            mediaPlayer = null;
        }
        if (adapter != null) {
            adapter.notifyDataSetChanged();
        }
    }

    private void confirmAndDownload(RemoteVoiceCatalog.RemoteVoice rv) {
        Activity act = getActivity();
        if (act == null) return;
        if (downloadingId != null) {
            Toast.makeText(act, "別のモデルをダウンロード中です", Toast.LENGTH_SHORT).show();
            return;
        }
        boolean installed = RemoteVoiceCatalog.isInstalled(act, rv, installedVoiceIds);
        double mb = rv.bytes / (1024.0 * 1024.0);
        String msg = String.format(Locale.US,
            "%s\nサイズ: %.1f MB (int4 GGUF)\n保存名: %s\nライセンス: Apache-2.0%s",
            rv.name, mb, rv.localFileName(),
            installed ? "\n\n※すでに導入済みです。上書き再ダウンロードしますか？" : "");

        new AlertDialog.Builder(act)
            .setTitle(installed ? "モデルを再ダウンロード" : "音声モデルをダウンロード")
            .setMessage(msg)
            .setPositiveButton("ダウンロード", (d, w) -> startDownload(rv))
            .setNeutralButton("試聴", (d, w) -> togglePreview(rv))
            .setNegativeButton("キャンセル", null)
            .show();
    }

    private void startDownload(RemoteVoiceCatalog.RemoteVoice rv) {
        Activity act = getActivity();
        if (act == null) return;
        downloadingId = rv.id;
        downloadPercent = 0;
        adapter.notifyDataSetChanged();

        netExec.execute(() -> {
            try {
                String savedName = RemoteVoiceCatalog.downloadAndInstall(act, rv, (received, total) -> {
                    int pct = total > 0 ? (int) Math.min(100, (received * 100L) / total) : -1;
                    if (pct != downloadPercent) {
                        downloadPercent = pct;
                        act.runOnUiThread(() -> {
                            if (isAdded()) adapter.notifyDataSetChanged();
                        });
                    }
                });
                Set<String> updatedInstalled = RemoteVoiceCatalog.collectInstalledVoiceIds(act);
                act.runOnUiThread(() -> {
                    if (!isAdded()) return;
                    downloadingId = null;
                    downloadPercent = -1;
                    installedVoiceIds = updatedInstalled;
                    adapter.notifyDataSetChanged();
                    if (act instanceof SettingsActivity) {
                        SettingsActivity sa = (SettingsActivity) act;
                        sa.updateStatus(sa.getLastStatus());
                    }
                    Toast.makeText(act, "追加しました: " + savedName, Toast.LENGTH_LONG).show();
                });
            } catch (Exception e) {
                act.runOnUiThread(() -> {
                    if (!isAdded()) return;
                    downloadingId = null;
                    downloadPercent = -1;
                    adapter.notifyDataSetChanged();
                    Toast.makeText(act, "ダウンロード失敗: " + e.getMessage(), Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    @Override
    public void onPause() {
        super.onPause();
        stopPreview();
    }

    @Override
    public void onDestroyView() {
        stopPreview();
        super.onDestroyView();
    }

    @Override
    public void onDestroy() {
        stopPreview();
        netExec.shutdownNow();
        previewExec.shutdownNow();
        super.onDestroy();
    }

    private final class VoiceAdapter extends BaseAdapter {
        private final Context ctx;
        private final float density;

        VoiceAdapter(Context ctx) {
            this.ctx = ctx;
            this.density = ctx.getResources().getDisplayMetrics().density;
        }

        @Override public int getCount() { return filteredVoices.size(); }
        @Override public Object getItem(int position) { return filteredVoices.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            RowHolder h;
            if (convertView == null) {
                int padH = Math.round(6 * density);
                int padV = Math.round(6 * density);

                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(padH, padV, padH, padV);

                LinearLayout textCol = new LinearLayout(ctx);
                textCol.setOrientation(LinearLayout.VERTICAL);

                TextView title = new TextView(ctx);
                title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
                title.setTypeface(null, Typeface.BOLD);
                textCol.addView(title);

                TextView sub = new TextView(ctx);
                sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
                textCol.addView(sub);

                row.addView(textCol, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                Button btnPreview = new Button(ctx, null, android.R.attr.buttonStyleSmall);
                btnPreview.setFocusable(false);
                btnPreview.setFocusableInTouchMode(false);
                btnPreview.setMinWidth(0);
                btnPreview.setMinimumWidth(0);
                row.addView(btnPreview);

                Button btnDownload = new Button(ctx, null, android.R.attr.buttonStyleSmall);
                btnDownload.setFocusable(false);
                btnDownload.setFocusableInTouchMode(false);
                btnDownload.setMinWidth(0);
                btnDownload.setMinimumWidth(0);
                row.addView(btnDownload);

                h = new RowHolder(title, sub, btnPreview, btnDownload);
                row.setTag(h);
                convertView = row;
            } else {
                h = (RowHolder) convertView.getTag();
            }

            RemoteVoiceCatalog.RemoteVoice rv = filteredVoices.get(position);
            boolean installed = RemoteVoiceCatalog.isInstalled(ctx, rv, installedVoiceIds);
            boolean isPlaying = rv.id.equals(playingId);
            boolean isLoadingPrev = rv.id.equals(loadingPreviewId);
            boolean isDownloading = rv.id.equals(downloadingId);

            h.title.setText(rv.name);
            double mb = rv.bytes / (1024.0 * 1024.0);
            h.sub.setText(String.format(Locale.US, "%.1f MB%s", mb, installed ? " ・ 導入済" : ""));

            if (isLoadingPrev) {
                h.btnPreview.setText("...");
                h.btnPreview.setEnabled(false);
            } else if (isPlaying) {
                h.btnPreview.setText("停止");
                h.btnPreview.setEnabled(true);
            } else {
                h.btnPreview.setText("試聴");
                h.btnPreview.setEnabled(rv.referenceWav != null && !rv.referenceWav.isEmpty());
            }
            h.btnPreview.setOnClickListener(v -> togglePreview(rv));

            if (isDownloading) {
                h.btnDownload.setText(downloadPercent >= 0 ? (downloadPercent + "%") : "...");
                h.btnDownload.setEnabled(false);
            } else if (installed) {
                h.btnDownload.setText("導入済");
                h.btnDownload.setEnabled(downloadingId == null);
            } else {
                h.btnDownload.setText("追加");
                h.btnDownload.setEnabled(downloadingId == null);
            }
            h.btnDownload.setOnClickListener(v -> confirmAndDownload(rv));

            return convertView;
        }
    }

    private static final class RowHolder {
        final TextView title;
        final TextView sub;
        final Button btnPreview;
        final Button btnDownload;

        RowHolder(TextView title, TextView sub, Button btnPreview, Button btnDownload) {
            this.title = title;
            this.sub = sub;
            this.btnPreview = btnPreview;
            this.btnDownload = btnDownload;
        }
    }
}
