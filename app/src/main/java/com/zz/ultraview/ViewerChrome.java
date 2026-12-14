package com.zz.ultraview;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.*;

/** View-only controls. Image gestures and decoding stay with the existing viewport. */
final class ViewerChrome {
    private static final int BAR=0xff10151d, INK=0xffeff5fa, MUTED=0xffa6b6c8, MINT=0xff77e3d2;
    final LinearLayout root, header, tools;
    final FrameLayout viewport;
    final TextView status, title;
    final Button recent, cancel, fit, actual, rotate, crop, last;
    private final ScrollView welcome;
    private final Context context;

    ViewerChrome(Context c, View.OnClickListener open, View.OnClickListener more) {
        context=c;
        root=column();
        root.setBackgroundColor(0xff0b0d11);
        header=row();
        header.setPadding(dp(16),dp(4),dp(4),dp(4));
        root.addView(header,-1,-2);
        LinearLayout info=column();
        title=text("UltraView",17,INK);
        title.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        status=text("本地看图",12,MUTED);
        status.setMaxLines(2);
        status.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(title);
        info.addView(status,-1,-2);
        info.setMinimumHeight(dp(48));
        info.setGravity(Gravity.CENTER_VERTICAL);
        info.setOnClickListener(v->new android.app.AlertDialog.Builder(c).setTitle(title.getText())
            .setMessage(status.getText()).setPositiveButton("关闭",null).show());
        header.addView(info,new LinearLayout.LayoutParams(0,-2,1));
        cancel=button("取消",0,0xff36272e,0xffffb8b8);
        cancel.setVisibility(View.GONE);
        header.addView(cancel);
        Button folder=button("",R.drawable.uv_open,0,MINT);
        folder.setContentDescription("打开图片");
        folder.setOnClickListener(open);
        header.addView(folder);
        Button menu=button("",R.drawable.uv_more,0,INK);
        menu.setContentDescription("更多工具");
        menu.setOnClickListener(more);
        header.addView(menu);

        viewport=new FrameLayout(c);
        root.addView(viewport,new LinearLayout.LayoutParams(-1,0,1));
        welcome=new ScrollView(c);
        welcome.setFillViewport(true);
        welcome.setBackgroundColor(0xff0b0d11);
        LinearLayout center=column();
        center.setGravity(Gravity.CENTER);
        center.setPadding(dp(20),dp(14),dp(20),dp(14));
        ImageView mark=new ImageView(c);
        mark.setImageResource(R.drawable.uv_layers);
        center.addView(mark,dp(52),dp(52));
        TextView heading=text("打开超大图片",23,INK);
        heading.setPadding(0,dp(16),0,dp(6));
        center.addView(heading);
        TextView formats=text("JPEG  ·  PNG  ·  TIFF  ·  BigTIFF",13,MUTED);
        formats.setPadding(0,0,0,dp(24));
        center.addView(formats);
        Button pick=button("选择图片",0,MINT,0xff08231f);
        pick.setOnClickListener(open);
        center.addView(pick,dp(192),-2);
        recent=button("继续查看上次图片",0,0,MINT);
        center.addView(recent,dp(192),-2);
        welcome.addView(center,-1,-2);
        viewport.addView(welcome,-1,-1);
        tools=row();
        tools.setPadding(dp(4),dp(4),dp(4),dp(6));
        root.addView(tools,-1,-2);
        fit=tool("适应",R.drawable.uv_fit);
        actual=tool("原图",R.drawable.uv_pixel);
        actual.setContentDescription("原始像素，1 比 1");
        rotate=tool("旋转",R.drawable.uv_rotate);
        crop=tool("裁剪",R.drawable.uv_crop);
        last=tool("全屏",R.drawable.uv_full);
        home(true);
    }

    void home(boolean visible) {
        welcome.setVisibility(visible?View.VISIBLE:View.GONE);
        tools.setVisibility(visible?View.GONE:View.VISIBLE);
    }
    void focus(boolean enabled) {
        header.setVisibility(enabled?View.GONE:View.VISIBLE);
        tools.setVisibility(enabled||welcome.getVisibility()==View.VISIBLE?View.GONE:View.VISIBLE);
    }
    void cropping(boolean active) {
        crop.setText(active?"取消":"裁剪");
        crop.setCompoundDrawablesWithIntrinsicBounds(0,active?R.drawable.uv_cancel:R.drawable.uv_crop,0,0);
        last.setText(active?"导出":"全屏");
        last.setTextColor(active?MINT:INK);
        last.setCompoundDrawablesWithIntrinsicBounds(0,active?R.drawable.uv_export:R.drawable.uv_full,0,0);
    }
    private Button tool(String label,int icon) {
        Button b=button(label,icon,0,INK);
        b.setTextSize(12);
        b.setPadding(0,dp(6),0,dp(6));
        b.setCompoundDrawablePadding(dp(3));
        tools.addView(b,new LinearLayout.LayoutParams(0,-2,1));
        return b;
    }
    private Button button(String label,int icon,int fill,int color) {
        Button b=new Button(context);
        b.setAllCaps(false);
        b.setText(label);
        b.setTextSize(15);
        b.setTextColor(color);
        b.setGravity(Gravity.CENTER);
        b.setMinimumHeight(dp(48)); b.setMinHeight(dp(48));
        b.setMinimumWidth(dp(48)); b.setMinWidth(dp(48));
        b.setStateListAnimator(null);
        b.setBackgroundTintList(null);
        GradientDrawable shape=new GradientDrawable();
        shape.setCornerRadius(dp(16));shape.setColor(fill);
        GradientDrawable mask=new GradientDrawable();
        mask.setCornerRadius(dp(16));mask.setColor(0xffffffff);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x3877e3d2),shape,mask));
        b.setPadding(dp(10),0,dp(10),0);
        if(icon!=0) {
            if(label.isEmpty()) b.setCompoundDrawablesWithIntrinsicBounds(icon,0,0,0);
            else b.setCompoundDrawablesWithIntrinsicBounds(0,icon,0,0);
        }
        return b;
    }
    private TextView text(String value,int size,int color) {
        TextView t=new TextView(context);
        t.setText(value);t.setTextColor(color);t.setTextSize(TypedValue.COMPLEX_UNIT_SP,size);
        return t;
    }
    private LinearLayout column(){
        LinearLayout l=new LinearLayout(context);l.setOrientation(LinearLayout.VERTICAL);return l;
    }
    private LinearLayout row(){
        LinearLayout l=new LinearLayout(context);l.setGravity(Gravity.CENTER_VERTICAL);l.setBackgroundColor(BAR);return l;
    }
    private int dp(int n){return Math.round(n*context.getResources().getDisplayMetrics().density);}
}
