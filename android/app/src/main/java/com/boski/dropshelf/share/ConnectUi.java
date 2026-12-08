package com.boski.dropshelf.share;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

/** Shared presentation primitives; no network, storage, or application-specific actions. */
final class ConnectUi {
    static final int ACTION_MIN_DP=52, CHIP_MIN_DP=48, CARD_RADIUS_DP=24;
    private final Context context;
    private final boolean dark;
    ConnectUi(Context context, boolean dark){this.context=context;this.dark=dark;}
    int dp(float v){return Math.round(v*context.getResources().getDisplayMetrics().density);}
    GradientDrawable shape(int color,int radius){GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(radius));return d;}
    void click(View v,int color,int radius,Runnable action){
        v.setBackground(new RippleDrawable(ColorStateList.valueOf(dark?0x22FFFFFF:0x16000000),shape(color,radius),shape(Color.WHITE,radius)));
        v.setOnClickListener(w->action.run());v.setFocusable(true);
    }
    TextView label(String value,int size,int color,boolean medium){
        TextView t=new TextView(context);t.setText(value);t.setTextSize(size);t.setTextColor(color);
        t.setTypeface(Typeface.create(medium?"sans-serif-medium":"sans-serif",Typeface.NORMAL));t.setIncludeFontPadding(false);t.setLineSpacing(dp(3),1);return t;
    }
    LinearLayout action(String name,View symbol,int foreground,int background,Runnable callback){
        LinearLayout b=new LinearLayout(context){@Override public CharSequence getAccessibilityClassName(){return android.widget.Button.class.getName();}};
        configureAction(b);
        if(symbol!=null){b.addView(symbol,new LinearLayout.LayoutParams(dp(21),dp(21)));LinearLayout.LayoutParams gap=new LinearLayout.LayoutParams(dp(9),1);b.addView(new View(context),gap);}
        TextView title=actionLabel(name,foreground);
        b.addView(title,new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,ViewGroup.LayoutParams.WRAP_CONTENT));
        click(b,background,18,callback);b.setContentDescription(name);return b;
    }
    void configureAction(LinearLayout b){
        b.setOrientation(LinearLayout.HORIZONTAL);b.setGravity(Gravity.CENTER);b.setMinimumHeight(dp(ACTION_MIN_DP));b.setBaselineAligned(false);b.setPadding(dp(14),dp(11),dp(14),dp(11));
    }
    TextView actionLabel(String name,int foreground){TextView title=label(name,14,foreground,true);title.setGravity(Gravity.CENTER);title.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);return title;}
    /** Compact visible capsule inside a 48dp minimum touch target. The capsule is never clipped by a fixed height. */
    LinearLayout chip(String name,boolean selected,int foreground,int background,Runnable callback){
        LinearLayout hit=new LinearLayout(context){@Override public CharSequence getAccessibilityClassName(){return android.widget.Button.class.getName();}};
        hit.setOrientation(LinearLayout.VERTICAL);hit.setGravity(Gravity.CENTER);hit.setMinimumHeight(dp(CHIP_MIN_DP));hit.setPadding(0,dp(3),0,dp(3));
        TextView t=label(name,13,foreground,false);t.setGravity(Gravity.CENTER);t.setPadding(dp(6),dp(6),dp(6),dp(6));t.setMinimumHeight(dp(34));
        t.setBackground(shape(background,24));t.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);hit.addView(t,new LinearLayout.LayoutParams(-1,-2));
        // Ripple remains constrained to the capsule while the enclosing view receives the full hit target.
        click(hit,Color.TRANSPARENT,24,callback);hit.setContentDescription(name);hit.setSelected(selected);return hit;
    }
    void updateChip(LinearLayout hit,boolean selected,int foreground,int background){
        TextView t=(TextView)hit.getChildAt(0);t.setTextColor(foreground);t.setBackground(shape(background,24));hit.setSelected(selected);
    }
    LinearLayout card(int background){LinearLayout c=new LinearLayout(context);c.setOrientation(LinearLayout.VERTICAL);c.setBackground(shape(background,CARD_RADIUS_DP));c.setPadding(dp(18),dp(17),dp(18),dp(17));return c;}
    LinearLayout fileRow(String name,String detail,View glyph,View arrow,int foreground,int muted,int soft){
        LinearLayout r=new LinearLayout(context);r.setOrientation(LinearLayout.HORIZONTAL);r.setGravity(Gravity.CENTER_VERTICAL);r.setPadding(dp(14),dp(14),dp(14),dp(14));r.setMinimumHeight(dp(72));
        LinearLayout tile=new LinearLayout(context);tile.setGravity(Gravity.CENTER);tile.setBackground(shape(soft,15));tile.addView(glyph,new LinearLayout.LayoutParams(dp(23),dp(23)));r.addView(tile,new LinearLayout.LayoutParams(dp(44),dp(44)));
        r.addView(new View(context),new LinearLayout.LayoutParams(dp(12),1));
        LinearLayout labels=new LinearLayout(context);labels.setOrientation(LinearLayout.VERTICAL);TextView filename=label(name,15,foreground,true);filename.setMaxLines(2);filename.setEllipsize(android.text.TextUtils.TruncateAt.END);filename.setBreakStrategy(android.text.Layout.BREAK_STRATEGY_SIMPLE);labels.addView(filename,new LinearLayout.LayoutParams(-1,-2));TextView desc=label(detail,12,muted,false);desc.setMaxLines(2);desc.setEllipsize(android.text.TextUtils.TruncateAt.END);LinearLayout.LayoutParams detailLp=new LinearLayout.LayoutParams(-1,-2);detailLp.topMargin=dp(5);labels.addView(desc,detailLp);r.addView(labels,new LinearLayout.LayoutParams(0,-2,1));r.addView(new View(context),new LinearLayout.LayoutParams(dp(8),1));r.addView(arrow,new LinearLayout.LayoutParams(dp(20),dp(20)));return r;
    }
    void styleSwitch(Switch s,int accent,int muted){
        s.setShowText(false);s.setSplitTrack(false);s.setSwitchMinWidth(dp(46));s.setMinimumHeight(dp(48));
        int[][] states={{-android.R.attr.state_enabled},{android.R.attr.state_checked},{}};
        s.setThumbTintList(new ColorStateList(states,new int[]{muted,accent,muted}));
        s.setTrackTintList(new ColorStateList(states,new int[]{dark?0xff353b48:0xffd4d9e3,dark?0xff536c98:0xffb2c9f1,dark?0xff525b69:0xffaab3c1}));
    }
}
