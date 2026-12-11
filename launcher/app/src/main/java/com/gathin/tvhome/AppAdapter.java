package com.gathin.tvhome;

import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.provider.Settings;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** CleanFrame List app rows: pinned {@code dock_apps} in order, then remaining apps alphabetically. */
public class AppAdapter extends RecyclerView.Adapter<AppAdapter.Holder> {

    private static final DecelerateInterpolator FOCUS_INTERPOLATOR = new DecelerateInterpolator();

    interface TileListener {
        void onTileFocused(int position);

        boolean onTileKey(int position, int keyCode);
    }

    static final class Entry {
        final String label;
        final ComponentName component;
        final String pkg;
        final ResolveInfo resolveInfo;
        final boolean hasIcon;

        Entry(String label, ComponentName component, ResolveInfo resolveInfo, boolean hasIcon) {
            this.label = label;
            this.component = component;
            this.pkg = component.getPackageName();
            this.resolveInfo = resolveInfo;
            this.hasIcon = hasIcon;
        }
    }

    private final Context ctx;
    private final TileListener listener;
    private final List<String> favourites;
    private final Set<String> hidden;
    private final boolean animations;
    private final List<Entry> items = new ArrayList<>();
    private final Map<String, Drawable> cleanIcons = new HashMap<>();
    private final Map<String, String> cleanLabels = new HashMap<>();

    AppAdapter(Context ctx, TileListener listener, Config cfg) {
        this.ctx = ctx;
        this.listener = listener;
        this.favourites = cfg.dockApps;
        this.hidden = new HashSet<>(cfg.hiddenApps);
        this.animations = cfg.animations;
        setHasStableIds(true);
    }

    void reload() {
        PackageManager pm = ctx.getPackageManager();
        Intent probe = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
        List<ResolveInfo> found = pm.queryIntentActivities(probe, 0);
        List<Entry> fresh = new ArrayList<>(found.size());
        cleanIcons.clear();
        cleanLabels.clear();
        for (ResolveInfo ri : found) {
            if (ri.activityInfo == null) continue;
            String pkg = ri.activityInfo.packageName;
            if (pkg.equals(ctx.getPackageName()) || hidden.contains(pkg)) continue;
            ComponentName component = new ComponentName(pkg, ri.activityInfo.name);
            String label = sanitizeLabel(String.valueOf(ri.loadLabel(pm)), pkg);
            boolean hasIcon = ri.activityInfo.icon != 0
                    || (ri.activityInfo.applicationInfo != null && ri.activityInfo.applicationInfo.icon != 0);
            fresh.add(new Entry(label, component, ri, hasIcon));
        }
        Collections.sort(fresh, (a, b) -> {
            int fa = favourites.indexOf(a.pkg), fb = favourites.indexOf(b.pkg);
            if (fa >= 0 || fb >= 0) {
                if (fa < 0) return 1;
                if (fb < 0) return -1;
                return Integer.compare(fa, fb);
            }
            return a.label.compareToIgnoreCase(b.label);
        });
        items.clear();
        items.addAll(fresh);
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_app_list, parent, false);
        return new Holder(v, listener, animations);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder h, int position) {
        Entry e = items.get(position);
        boolean focused = h.card.isFocused();
        h.card.animate().cancel();
        h.card.setAlpha(focused ? 1f : 0.72f);
        h.card.setScaleX(focused && animations ? 1.04f : 1f);
        h.card.setScaleY(focused && animations ? 1.04f : 1f);
        h.icon.setImageDrawable(getCleanIcon(e));
        h.label.setText(cleanLabel(e));
        h.card.setOnClickListener(v -> launch(e));
        h.card.setOnLongClickListener(v -> {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + e.pkg));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                ctx.startActivity(i);
            } catch (ActivityNotFoundException ignored) {
            }
            return true;
        });
    }

    private void launch(Entry e) {
        Intent i = new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
                .setComponent(e.component)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        try {
            ctx.startActivity(i);
        } catch (Exception ex) {
            Toast.makeText(ctx, ctx.getString(R.string.cant_open, cleanLabel(e)), Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    @Override
    public long getItemId(int position) {
        return items.get(position).component.flattenToShortString().hashCode();
    }

    String keyAt(int position) {
        return position >= 0 && position < items.size()
                ? items.get(position).component.flattenToShortString() : null;
    }

    int positionOf(String key) {
        if (key == null) return -1;
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i).component.flattenToShortString().equals(key)) return i;
        }
        return -1;
    }

    private Drawable getCleanIcon(Entry e) {
        if (e == null || e.pkg == null) return null;
        Drawable cached = cleanIcons.get(e.pkg);
        if (cached != null) return cached;

        int res = cleanIconRes(e.pkg.toLowerCase(Locale.ROOT));
        if (res != 0) {
            Drawable d = ctx.getDrawable(res);
            if (d != null) {
                cleanIcons.put(e.pkg, d);
                return d;
            }
        }
        if (e.hasIcon && e.resolveInfo != null) {
            try {
                Drawable raw = e.resolveInfo.loadIcon(ctx.getPackageManager());
                if (raw != null) {
                    Drawable silhouette = whiteSilhouette(raw);
                    cleanIcons.put(e.pkg, silhouette);
                    return silhouette;
                }
            } catch (Exception ignored) {
            }
        }
        Drawable monogram = new MonogramDrawable(cleanLabel(e),
                ctx.getResources().getFont(R.font.outfit_medium));
        cleanIcons.put(e.pkg, monogram);
        return monogram;
    }

    private static int cleanIconRes(String pkg) {
        if (pkg.contains("netflix")) return R.drawable.ic_clean_netflix;
        if (pkg.contains("amazonvideo") || pkg.contains("primevideo")) return R.drawable.ic_clean_primevideo;
        if (pkg.contains("youtube")) return R.drawable.ic_clean_youtube;
        if (pkg.contains("hotstar")) return R.drawable.ic_clean_hotstar;
        if (pkg.contains("disney")) return R.drawable.ic_clean_disneyplus;
        if (pkg.contains("apple") || pkg.contains("appletv")) return R.drawable.ic_clean_appletv;
        if (pkg.contains("spotify")) return R.drawable.ic_clean_spotify;
        if (pkg.contains("sonyliv")) return R.drawable.ic_clean_sonyliv;
        if (pkg.contains("stremio")) return R.drawable.ic_clean_stremio;
        if (pkg.contains("mediacenter") || pkg.contains("usbmedia")) return R.drawable.ic_clean_mediacenter;
        if (pkg.contains("vending") || pkg.contains("playstore")) return R.drawable.ic_clean_playstore;
        if (pkg.contains("settings")) return R.drawable.ic_clean_settings;
        return 0;
    }

    private Drawable whiteSilhouette(Drawable icon) {
        Drawable source = icon;
        if (icon instanceof AdaptiveIconDrawable) {
            Drawable foreground = ((AdaptiveIconDrawable) icon).getForeground();
            if (foreground != null && foreground.getIntrinsicWidth() > 0) source = foreground;
        }
        int size = Math.max(96, Math.round(48 * ctx.getResources().getDisplayMetrics().density));
        Bitmap src = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Drawable copy = source.getConstantState() != null
                ? source.getConstantState().newDrawable().mutate() : source.mutate();
        copy.setBounds(0, 0, size, size);
        copy.draw(new Canvas(src));

        int[] px = new int[size * size];
        src.getPixels(px, 0, size, 0, 0, size, size);
        for (int i = 0; i < px.length; i++) {
            int p = px[i];
            int lum = (Color.red(p) * 77 + Color.green(p) * 151 + Color.blue(p) * 28) >> 8;
            int t = Math.max(0, Math.min(255, (lum - 48) * 255 / 207));
            px[i] = ((Color.alpha(p) * t / 255) << 24) | 0x00FFFFFF;
        }
        src.setPixels(px, 0, size, 0, 0, size, size);
        return new BitmapDrawable(ctx.getResources(), src);
    }

    private String cleanLabel(Entry e) {
        if (e == null || e.pkg == null) return getCleanLabel(e);
        String cached = cleanLabels.get(e.pkg);
        if (cached != null) return cached;
        String label = getCleanLabel(e);
        cleanLabels.put(e.pkg, label);
        return label;
    }

    static String getCleanLabel(Entry e) {
        if (e == null) return "";
        if (e.pkg != null) {
            String pkg = e.pkg.toLowerCase(Locale.ROOT);
            if (pkg.contains("netflix")) return "Netflix";
            if (pkg.contains("amazonvideo") || pkg.contains("primevideo")) return "Prime Video";
            if (pkg.contains("youtube.tvmusic")) return "YouTube Music";
            if (pkg.contains("youtube")) return "YouTube";
            if (pkg.contains("hotstar")) return "JioHotstar";
            if (pkg.contains("disney")) return "Disney+";
            if (pkg.contains("apple") || pkg.contains("appletv")) return "Apple TV";
            if (pkg.contains("spotify")) return "Spotify";
            if (pkg.contains("sonyliv")) return "Sony LIV";
            if (pkg.contains("stremio")) return "Stremio";
            if (pkg.contains("mediacenter") || pkg.contains("usbmedia")) return "Media Center";
            if (pkg.contains("vending") || pkg.contains("playstore")) return "Play Store";
            if (pkg.contains("settings")) return "Settings";
        }
        return e.label != null ? e.label : "";
    }

    /** Strips control characters, bidi overrides, and line separators; falls back to {@code fallback}. */
    static String sanitizeLabel(String s, String fallback) {
        if (s == null) return fallback;
        StringBuilder b = new StringBuilder(Math.min(s.length(), 48));
        boolean space = true;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            int type = Character.getType(c);
            boolean blank = c == ' ' || Character.isISOControl(c) || Character.isWhitespace(c)
                    || type == Character.FORMAT || type == Character.LINE_SEPARATOR
                    || type == Character.PARAGRAPH_SEPARATOR || type == Character.SPACE_SEPARATOR;
            if (blank) {
                if (!space) b.append(' ');
                space = true;
                continue;
            }
            boolean pair = Character.isHighSurrogate(c) && i + 1 < s.length()
                    && Character.isLowSurrogate(s.charAt(i + 1));
            if (b.length() + (pair ? 2 : 1) > 40) break;
            b.append(c);
            if (pair) b.append(s.charAt(++i));
            space = false;
        }
        String out = b.toString().trim();
        return out.isEmpty() ? fallback : out;
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final View card;
        final ImageView icon;
        final TextView label;

        Holder(View v, TileListener listener, boolean animations) {
            super(v);
            card = v.findViewById(R.id.card);
            icon = v.findViewById(R.id.icon);
            label = v.findViewById(R.id.label);

            card.setOnKeyListener((view, keyCode, event) -> {
                if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (keyCode != KeyEvent.KEYCODE_DPAD_UP && keyCode != KeyEvent.KEYCODE_DPAD_DOWN
                        && keyCode != KeyEvent.KEYCODE_DPAD_LEFT && keyCode != KeyEvent.KEYCODE_DPAD_RIGHT) {
                    return false;
                }
                int pos = getBindingAdapterPosition();
                return listener != null && pos != RecyclerView.NO_POSITION && listener.onTileKey(pos, keyCode);
            });

            card.setOnFocusChangeListener((view, focused) -> {
                view.animate().cancel();
                float s = focused && animations ? 1.04f : 1.0f;
                float a = focused ? 1.0f : 0.72f;
                if (!animations) {
                    view.setScaleX(s);
                    view.setScaleY(s);
                    view.setAlpha(a);
                } else {
                    view.animate().scaleX(s).scaleY(s).alpha(a)
                            .setDuration(160)
                            .setInterpolator(FOCUS_INTERPOLATOR)
                            .start();
                }
                int pos = getBindingAdapterPosition();
                if (focused && listener != null && pos != RecyclerView.NO_POSITION) {
                    listener.onTileFocused(pos);
                }
            });
        }
    }
}
