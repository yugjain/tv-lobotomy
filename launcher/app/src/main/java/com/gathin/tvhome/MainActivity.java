package com.gathin.tvhome;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.SoundEffectConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.AnimationUtils;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LayoutAnimationController;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * CleanFrame List TV home: vertical app list on the left, full-bleed wallpaper with subtle corner
 * scrims, top-right clock and date, bottom-right Inputs & Settings, and bottom-center daily message.
 */
public class MainActivity extends Activity implements AppAdapter.TileListener {

    private static final DecelerateInterpolator FOCUS_INTERPOLATOR = new DecelerateInterpolator();
    private static final DecelerateInterpolator POPUP_INTERPOLATOR = new DecelerateInterpolator(1.6f);

    // Static so focus survives Activity recreation while another app is open.
    private static int lastFocused = 0;
    private static String lastFocusedKey;

    private String liveTvPkg;
    private String liveTvAction;
    private String inputAction;
    private String sourcePanelService;
    private String sourcePanelAction;
    private boolean animations;
    private float density;

    private FrameLayout root;
    private ListScrimView listScrim;
    private RecyclerView grid;
    private AppAdapter adapter;
    private TextView listDate;
    private View listQuietUtils;
    private TextView btnListInputs;
    private TextView btnListSettings;
    private TextView messageView;
    private PopupWindow openPopup;

    private boolean tilesBuilt;
    private boolean appsDirty;
    private boolean started;
    private boolean focusTopOnResume;

    private final BroadcastReceiver packageReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_PACKAGE_REMOVED.equals(intent.getAction())
                    && intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return;
            if (started) reloadApps(false);
            else appsDirty = true;
        }
    };

    private final BroadcastReceiver dateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            updateListDate();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        density = getResources().getDisplayMetrics().density;

        Config cfg = Config.load(this);
        animations = cfg.animations;
        liveTvPkg = cfg.liveTvPackage;
        liveTvAction = cfg.liveTvAction;
        inputAction = cfg.inputAction;
        sourcePanelService = cfg.sourcePanelService;
        sourcePanelAction = cfg.sourcePanelAction;

        root = findViewById(R.id.root);
        root.setBackgroundColor(cfg.backgroundColor);
        listScrim = findViewById(R.id.listScrim);
        if (cfg.wallpaper != null) showWallpaper(cfg.wallpaper);

        TextView listClock = findViewById(R.id.listClock);
        listDate = findViewById(R.id.listDate);
        if (listClock != null) listClock.setShadowLayer(8f * density, 0f, 2f * density, 0x73000000);
        if (listDate != null) {
            listDate.setShadowLayer(8f * density, 0f, 2f * density, 0x73000000);
            updateListDate();
        }

        listQuietUtils = findViewById(R.id.listQuietUtils);
        btnListInputs = findViewById(R.id.btnListInputs);
        btnListSettings = findViewById(R.id.btnListSettings);
        setupQuietButtons();

        addMessageView();
        OverlayService.setHomeVisible(true);
        syncMessage();

        grid = findViewById(R.id.grid);
        grid.setLayoutManager(new LinearLayoutManager(this, RecyclerView.VERTICAL, false));
        grid.setHasFixedSize(true);
        grid.setItemAnimator(null);
        if (animations) {
            grid.setLayoutAnimation(new LayoutAnimationController(
                    AnimationUtils.loadAnimation(this, R.anim.tile_enter), 0.06f));
        }
        adapter = new AppAdapter(this, this, cfg);
        grid.setAdapter(adapter);

        IntentFilter packageFilter = new IntentFilter();
        packageFilter.addAction(Intent.ACTION_PACKAGE_ADDED);
        packageFilter.addAction(Intent.ACTION_PACKAGE_REMOVED);
        packageFilter.addAction(Intent.ACTION_PACKAGE_CHANGED);
        packageFilter.addDataScheme("package");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(packageReceiver, packageFilter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(packageReceiver, packageFilter);
        }
    }

    private void setupQuietButtons() {
        for (TextView btn : new TextView[]{btnListInputs, btnListSettings}) {
            if (btn == null) continue;
            btn.setShadowLayer(8f * density, 0f, 2f * density, 0x73000000);
            btn.setOnFocusChangeListener((v, focused) -> {
                v.animate().cancel();
                float s = focused && animations ? 1.04f : 1.0f;
                if (!animations) {
                    v.setScaleX(s);
                    v.setScaleY(s);
                } else {
                    v.animate().scaleX(s).scaleY(s)
                            .setDuration(160)
                            .setInterpolator(FOCUS_INTERPOLATOR)
                            .start();
                }
            });
        }
        if (btnListInputs != null) btnListInputs.setOnClickListener(v -> showInputs());
        if (btnListSettings != null) {
            btnListSettings.setOnClickListener(v -> open(systemIntent(Settings.ACTION_SETTINGS)));
        }
        View.OnKeyListener quietUtilKey = (v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                focusTile(lastFocused);
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) return true;
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP && v.getId() == R.id.btnListInputs) return true;
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN && v.getId() == R.id.btnListSettings) return true;
            return false;
        };
        if (btnListInputs != null) btnListInputs.setOnKeyListener(quietUtilKey);
        if (btnListSettings != null) btnListSettings.setOnKeyListener(quietUtilKey);
    }

    /** Decodes the theme wallpaper at display cover size in RGB_565 (half the GPU memory of ARGB_8888). */
    private void showWallpaper(File file) {
        try {
            DisplayMetrics dm = getResources().getDisplayMetrics();
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getPath(), opts);
            int w = opts.outWidth, h = opts.outHeight;
            if (w <= 0 || h <= 0) return;
            int sample = WallpaperSize.sampleSize(w, h, dm.widthPixels, dm.heightPixels);
            if (!WallpaperSize.accepted(w / sample, h / sample)) return;
            opts.inJustDecodeBounds = false;
            opts.inSampleSize = sample;
            int[] scale = WallpaperSize.coverScale(w / sample, h / sample, dm.widthPixels, dm.heightPixels);
            if (scale != null) {
                opts.inScaled = true;
                opts.inDensity = scale[0];
                opts.inTargetDensity = scale[1];
            }
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            Bitmap bmp = BitmapFactory.decodeFile(file.getPath(), opts);
            if (bmp == null) return;
            if (listScrim != null) listScrim.updateFromWallpaper(bmp);
            ImageView wall = new ImageView(this);
            wall.setScaleType(ImageView.ScaleType.CENTER_CROP);
            wall.setImageBitmap(bmp);
            root.addView(wall, 0, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } catch (Exception | OutOfMemoryError ignored) {
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent == null || !intent.hasCategory(Intent.CATEGORY_HOME)) return;
        grid.scrollToPosition(0);
        lastFocused = 0;
        lastFocusedKey = adapter.getItemCount() > 0 ? adapter.keyAt(0) : null;
        focusTopOnResume = true;
    }

    @Override
    protected void onStart() {
        super.onStart();
        started = true;
        IntentFilter dateFilter = new IntentFilter();
        dateFilter.addAction(Intent.ACTION_DATE_CHANGED);
        dateFilter.addAction(Intent.ACTION_TIME_CHANGED);
        dateFilter.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(dateReceiver, dateFilter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(dateReceiver, dateFilter);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateListDate();
        if (!tilesBuilt || appsDirty) {
            boolean firstBuild = !tilesBuilt;
            appsDirty = false;
            reloadApps(firstBuild);
        }
        if (focusTopOnResume) {
            focusTopOnResume = false;
            grid.scrollToPosition(0);
            grid.post(() -> focusTile(0));
        }
        OverlayService.setHomeVisible(true);
        syncMessage();
    }

    @Override
    protected void onPause() {
        super.onPause();
        OverlayService.setHomeVisible(false);
        if (openPopup != null) openPopup.dismiss();
    }

    @Override
    protected void onStop() {
        super.onStop();
        started = false;
        try {
            unregisterReceiver(dateReceiver);
        } catch (IllegalArgumentException ignored) {
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        try {
            unregisterReceiver(packageReceiver);
        } catch (IllegalArgumentException ignored) {
        }
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        // Home screen: Back goes nowhere.
    }

    private void reloadApps(boolean animate) {
        final String returnKey = lastFocusedKey;
        final int returnSlot = lastFocused;
        final boolean restoreFocus = animate || grid.hasFocus();
        adapter.reload();
        lastFocusedKey = returnKey;
        lastFocused = returnSlot;
        tilesBuilt = true;
        if (animate && animations) grid.scheduleLayoutAnimation();
        if (restoreFocus) {
            grid.post(() -> {
                int pos = adapter.positionOf(returnKey);
                focusTile(pos >= 0 ? pos : returnSlot);
            });
        } else {
            int pos = adapter.positionOf(returnKey);
            lastFocused = Math.max(0, Math.min(pos >= 0 ? pos : returnSlot, adapter.getItemCount() - 1));
            lastFocusedKey = adapter.keyAt(lastFocused);
        }
    }

    private void updateListDate() {
        if (listDate == null) return;
        listDate.setText(new SimpleDateFormat("EEE d MMM", Locale.getDefault()).format(new Date()));
    }

    // ---- daily message ---------------------------------------------------------------------------

    private void addMessageView() {
        messageView = MessageView.create(this);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.BOTTOM
                | (MessageConfig.MESSAGE_POSITION == MessageConfig.Position.BOTTOM_CENTER
                ? Gravity.CENTER_HORIZONTAL : Gravity.END);
        int height = root.getHeight() > 0
                ? root.getHeight() : getResources().getDisplayMetrics().heightPixels;
        lp.bottomMargin = MessageView.bottomMarginPx(height);
        if (MessageConfig.MESSAGE_POSITION == MessageConfig.Position.BOTTOM_RIGHT) {
            lp.rightMargin = MessageView.sideMarginPx(this);
        }
        root.addView(messageView, lp);
        root.addOnLayoutChangeListener((v, left, top, right, bottom, ol, ot, or, ob) -> {
            int rootHeight = bottom - top;
            if (rootHeight <= 0) return;
            int margin = MessageView.bottomMarginPx(rootHeight);
            if (lp.bottomMargin != margin) {
                lp.bottomMargin = margin;
                messageView.setLayoutParams(lp);
            }
        });
    }

    private void syncMessage() {
        if (Settings.canDrawOverlays(this)) OverlayService.start(this);
        else OverlayService.stop(this);
        if (messageView != null) {
            messageView.setText(MessageConfig.messageForToday());
            messageView.setVisibility(View.VISIBLE);
        }
    }

    // ---- navigation ------------------------------------------------------------------------------

    @Override
    public void onTileFocused(int position) {
        lastFocused = position;
        lastFocusedKey = adapter.keyAt(position);
    }

    @Override
    public boolean onTileKey(int position, int keyCode) {
        int count = adapter.getItemCount();
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            if (position > 0) {
                focusTile(position - 1);
                grid.playSoundEffect(SoundEffectConstants.NAVIGATION_UP);
            }
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            if (position < count - 1) {
                focusTile(position + 1);
                grid.playSoundEffect(SoundEffectConstants.NAVIGATION_DOWN);
            }
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) return true;
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            if (listQuietUtils != null && listQuietUtils.getVisibility() == View.VISIBLE
                    && btnListInputs != null) {
                btnListInputs.requestFocus();
            }
            return true;
        }
        return false;
    }

    private void focusTile(int position) {
        int count = adapter.getItemCount();
        if (count == 0) {
            if (btnListSettings != null) btnListSettings.requestFocus();
            return;
        }
        final int pos = Math.max(0, Math.min(position, count - 1));
        RecyclerView.ViewHolder vh = grid.findViewHolderForAdapterPosition(pos);
        if (vh != null) {
            View card = vh.itemView.findViewById(R.id.card);
            if (card.isFocused()) onTileFocused(pos);
            else card.requestFocus();
            return;
        }
        if (!animations) {
            grid.scrollToPosition(pos);
            grid.post(() -> {
                RecyclerView.ViewHolder h = grid.findViewHolderForAdapterPosition(pos);
                if (h != null) h.itemView.findViewById(R.id.card).requestFocus();
            });
            return;
        }
        grid.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(@NonNull RecyclerView rv, int newState) {
                if (newState != RecyclerView.SCROLL_STATE_IDLE) return;
                rv.removeOnScrollListener(this);
                RecyclerView.ViewHolder h = rv.findViewHolderForAdapterPosition(pos);
                View target = h != null ? h.itemView.findViewById(R.id.card) : rv.getChildAt(0);
                if (target != null) target.requestFocus();
            }
        });
        grid.smoothScrollToPosition(pos);
    }

    // ---- inputs and system settings --------------------------------------------------------------

    private Intent systemIntent(String standardAction) {
        Intent i = new Intent(standardAction);
        if (i.resolveActivity(getPackageManager()) != null) return i;
        i = new Intent().setComponent(new ComponentName(
                "com.xiaomi.mitv.settings", "com.xiaomi.mitv.settings.entry.MainActivity"));
        if (i.resolveActivity(getPackageManager()) != null) return i;
        return new Intent(standardAction);
    }

    private Intent liveTvIntent() {
        if (liveTvPkg.isEmpty()) return null;
        Intent i = getPackageManager().getLeanbackLaunchIntentForPackage(liveTvPkg);
        if (i != null || liveTvAction.isEmpty()) return i;
        Intent byAction = new Intent(liveTvAction).setPackage(liveTvPkg);
        return getPackageManager().resolveActivity(byAction, 0) != null ? byAction : null;
    }

    private void openSourcePanel() {
        Intent i = new Intent(sourcePanelAction);
        ComponentName c = ComponentName.unflattenFromString(sourcePanelService);
        if (c != null) i.setComponent(c);
        try {
            startService(i);
        } catch (Exception e) {
            Toast.makeText(this, R.string.not_available, Toast.LENGTH_SHORT).show();
        }
    }

    private void open(Intent i) {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(i);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.not_available, Toast.LENGTH_SHORT).show();
        }
    }

    private void openInput(String inputId) {
        Uri uri = TvContract.buildChannelUriForPassthroughInput(inputId);
        Intent view = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "vnd.android.cursor.item/channel")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(view);
            return;
        } catch (ActivityNotFoundException e) {
            if (inputAction.isEmpty()) {
                Toast.makeText(this, R.string.not_available, Toast.LENGTH_SHORT).show();
                return;
            }
        }
        open(new Intent(inputAction).setDataAndType(uri, "vnd.android.cursor.item/channel"));
    }

    private void showInputs() {
        if (btnListInputs == null) return;
        View panel = getLayoutInflater().inflate(R.layout.popup_inputs, root, false);
        LinearLayout rows = panel.findViewById(R.id.rows);
        int width = Math.max(btnListInputs.getWidth(), (int) (150 * density));
        PopupWindow popup = new PopupWindow(panel, width, ViewGroup.LayoutParams.WRAP_CONTENT, true);
        popup.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        popup.setOutsideTouchable(true);
        popup.setAnimationStyle(0);
        popup.setElevation(0f);
        popup.setOnDismissListener(() -> {
            if (openPopup == popup) openPopup = null;
        });

        TvInputManager tim = (TvInputManager) getSystemService(TV_INPUT_SERVICE);
        boolean sawNonHdmi = false;
        String tunerId = null;
        boolean tunerIsHw = false;
        if (tim != null) {
            List<TvInputInfo> inputs = new ArrayList<>(tim.getTvInputList());
            Collections.sort(inputs, (a, b) -> {
                boolean ha = a.getType() == TvInputInfo.TYPE_HDMI;
                boolean hb = b.getType() == TvInputInfo.TYPE_HDMI;
                if (ha != hb) return ha ? -1 : 1;
                return String.valueOf(a.loadLabel(this))
                        .compareToIgnoreCase(String.valueOf(b.loadLabel(this)));
            });
            int hdmiPorts = 0, hdmiConnected = 0;
            for (TvInputInfo info : inputs) {
                if (!info.isPassthroughInput() || info.getType() != TvInputInfo.TYPE_HDMI) continue;
                hdmiPorts++;
                if (tim.getInputState(info.getId()) == TvInputManager.INPUT_STATE_CONNECTED) hdmiConnected++;
            }
            boolean hdmiStateBogus = hdmiPorts > 1 && hdmiConnected == hdmiPorts;
            for (TvInputInfo info : inputs) {
                if (info.getType() == TvInputInfo.TYPE_TUNER
                        && (info.getServiceInfo().applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0) {
                    boolean hw = info.getId().matches(".*/HW\\d+$");
                    if (tunerId == null || (hw && !tunerIsHw)
                            || (hw == tunerIsHw && info.getId().compareTo(tunerId) < 0)) {
                        tunerId = info.getId();
                        tunerIsHw = hw;
                    }
                }
                if (!info.isPassthroughInput()) continue;
                CharSequence l = info.loadLabel(this);
                String label = l == null ? info.getId() : l.toString();
                boolean hdmi = info.getType() == TvInputInfo.TYPE_HDMI;
                if (hdmi && !label.toUpperCase(Locale.ROOT).contains("HDMI")) label = "HDMI " + label;
                final String id = info.getId();
                int state = hdmi && hdmiStateBogus ? -1 : tim.getInputState(id);
                if (!hdmi && rows.getChildCount() > 0 && !sawNonHdmi) addSeparator(rows);
                if (!hdmi) sawNonHdmi = true;
                addInputRow(rows, popup, hdmi ? R.drawable.ic_input : R.drawable.ic_av, label, state,
                        () -> openInput(id));
            }
        }
        if (rows.getChildCount() == 0 && !sourcePanelService.isEmpty()) {
            addInputRow(rows, popup, R.drawable.ic_input, getString(R.string.inputs), -1, this::openSourcePanel);
        }
        Intent liveTv = liveTvIntent();
        if (liveTv != null && tunerId != null) {
            liveTv = new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(TvContract.buildChannelUriForPassthroughInput(tunerId),
                            "vnd.android.cursor.item/channel")
                    .setPackage(liveTvPkg);
        }
        if (liveTv != null) {
            if (rows.getChildCount() > 0) addSeparator(rows);
            final Intent liveTvIntent = liveTv;
            addInputRow(rows, popup, R.drawable.ic_livetv, getString(R.string.live_tv), -1,
                    () -> open(liveTvIntent));
        }
        if (rows.getChildCount() == 0) {
            Toast.makeText(this, R.string.no_inputs, Toast.LENGTH_SHORT).show();
            return;
        }

        panel.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        popup.setWidth(Math.max(width, panel.getMeasuredWidth()));
        int gap = (int) (10 * density);
        int dy = -(btnListInputs.getHeight() + panel.getMeasuredHeight() + gap);
        openPopup = popup;
        if (animations) {
            panel.setAlpha(0f);
            panel.setPivotY(panel.getMeasuredHeight());
            panel.setScaleY(0.92f);
            panel.setTranslationY(gap);
            popup.showAsDropDown(btnListInputs, 0, dy, Gravity.END);
            panel.animate().alpha(1f).scaleY(1f).translationY(0f).setDuration(220)
                    .setInterpolator(POPUP_INTERPOLATOR).start();
        } else {
            popup.showAsDropDown(btnListInputs, 0, dy, Gravity.END);
        }
        rows.getChildAt(0).requestFocus();
    }

    private void addSeparator(LinearLayout rows) {
        View line = new View(this);
        line.setBackgroundColor(0x1FFFFFFF);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, (int) density));
        int m = (int) (6 * density), h = (int) (12 * density);
        lp.setMargins(h, m, h, m);
        rows.addView(line, lp);
    }

    private void addInputRow(LinearLayout rows, PopupWindow popup, int iconRes, String title,
                             int state, Runnable action) {
        View row = getLayoutInflater().inflate(R.layout.item_input, rows, false);
        ((ImageView) row.findViewById(R.id.icon)).setImageResource(iconRes);
        ((TextView) row.findViewById(R.id.title)).setText(title);
        TextView status = row.findViewById(R.id.status);
        View dot = row.findViewById(R.id.dot);
        if (state == TvInputManager.INPUT_STATE_CONNECTED) {
            status.setText(R.string.connected);
            dot.setVisibility(View.VISIBLE);
        } else if (state == TvInputManager.INPUT_STATE_DISCONNECTED) {
            status.setText(R.string.not_connected);
            dot.setVisibility(View.GONE);
        } else {
            status.setVisibility(View.GONE);
            dot.setVisibility(View.GONE);
        }
        row.setOnClickListener(v -> {
            popup.dismiss();
            action.run();
        });
        rows.addView(row);
    }
}
