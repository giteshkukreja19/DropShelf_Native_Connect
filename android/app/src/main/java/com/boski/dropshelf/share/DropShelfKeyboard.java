package com.boski.dropshelf.share;

import android.inputmethodservice.InputMethodService;
import android.view.inputmethod.*;
import android.view.*;
import android.widget.*;
import android.content.*;
import android.text.InputType;
import android.graphics.drawable.GradientDrawable;
import java.util.Locale;

/** Optional basic English keyboard. No keystroke collection, dictionary, or network code. */
public final class DropShelfKeyboard extends InputMethodService {
    static volatile boolean sensitiveEditor;
    private LinearLayout panel;
    private boolean shift,symbols;
    private int dp(float n){return Math.round(n*getResources().getDisplayMetrics().density);}
    @Override public View onCreateInputView(){panel=new LinearLayout(this);panel.setOrientation(LinearLayout.VERTICAL);panel.setPadding(dp(3),dp(3),dp(3),dp(4));panel.setBackgroundColor(getColor(R.color.ds_card));render();return panel;}
    @Override public void onStartInput(EditorInfo info,boolean restarting){super.onStartInput(info,restarting);int t=info==null?0:info.inputType;int v=t&InputType.TYPE_MASK_VARIATION;int c=t&InputType.TYPE_MASK_CLASS;sensitiveEditor=(c==InputType.TYPE_CLASS_TEXT&&(v==InputType.TYPE_TEXT_VARIATION_PASSWORD||v==InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD||v==InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD))||(c==InputType.TYPE_CLASS_NUMBER&&v==InputType.TYPE_NUMBER_VARIATION_PASSWORD);symbols=c==InputType.TYPE_CLASS_NUMBER||c==InputType.TYPE_CLASS_PHONE;shift=false;}
    @Override public void onStartInputView(EditorInfo info,boolean restarting){super.onStartInputView(info,restarting);if(panel!=null)render();}
    @Override public void onFinishInput(){sensitiveEditor=false;super.onFinishInput();}
    @Override public void onDestroy(){sensitiveEditor=false;super.onDestroy();}
    private LinearLayout row(){LinearLayout r=new LinearLayout(this);r.setGravity(Gravity.CENTER);panel.addView(r,new LinearLayout.LayoutParams(-1,-2));return r;}
    private void key(LinearLayout row,String label,float weight,Runnable action,boolean special){Button b=new Button(this);b.setAllCaps(false);b.setText(label);b.setTextSize(16);b.setTextColor(getColor(special?R.color.ds_accent_ink:R.color.ds_text));b.setPadding(0,0,0,0);b.setMinimumWidth(0);b.setMinWidth(0);b.setStateListAnimator(null);GradientDrawable bg=new GradientDrawable();bg.setColor(getColor(special?R.color.ds_control:R.color.ds_background));bg.setCornerRadius(dp(8));b.setBackgroundTintList(null);b.setBackground(bg);LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,dp(45),weight);p.setMargins(dp(2),dp(2),dp(2),dp(2));row.addView(b,p);b.setOnClickListener(w->action.run());}
    private void put(String text){InputConnection ic=getCurrentInputConnection();if(ic!=null)ic.commitText(text,1);if(shift){shift=false;render();}}
    private void back(){InputConnection ic=getCurrentInputConnection();if(ic!=null){CharSequence selection=ic.getSelectedText(0);if(selection!=null&&selection.length()>0)ic.commitText("",1);else ic.deleteSurroundingTextInCodePoints(1,0);}}
    private void enter(){InputConnection ic=getCurrentInputConnection();if(ic==null)return;EditorInfo info=getCurrentInputEditorInfo();int action=info==null?EditorInfo.IME_ACTION_NONE:info.imeOptions&EditorInfo.IME_MASK_ACTION;if(action!=EditorInfo.IME_ACTION_NONE&&action!=EditorInfo.IME_ACTION_UNSPECIFIED&&(info.imeOptions&EditorInfo.IME_FLAG_NO_ENTER_ACTION)==0)ic.performEditorAction(action);else ic.commitText("\n",1);}
    private void render(){if(panel==null)return;panel.removeAllViews();String[] rows=symbols?new String[]{"1234567890","@#$%&-+()","!?/:;_\""}:new String[]{"qwertyuiop","asdfghjkl","zxcvbnm"};for(int i=0;i<rows.length;i++){LinearLayout r=row();if(i==2&&!symbols)key(r,"⇧",1.4f,()->{shift=!shift;render();},true);for(int j=0;j<rows[i].length();j++){String value=rows[i].substring(j,j+1);if(shift&&!symbols)value=value.toUpperCase(Locale.ROOT);final String ch=value;key(r,ch,1f,()->put(ch),false);}if(i==2)key(r,"⌫",1.4f,this::back,true);}LinearLayout bottom=row();key(bottom,symbols?"ABC":"?123",1.6f,()->{symbols=!symbols;shift=false;render();},true);key(bottom,"🌐",1.2f,()->{InputMethodManager m=getSystemService(InputMethodManager.class);if(m!=null)m.showInputMethodPicker();},true);key(bottom,",",1f,()->put(","),false);key(bottom,"Space",4f,()->put(" "),false);key(bottom,".",1f,()->put("."),false);key(bottom,"↵",1.5f,this::enter,true);}
}
