package cam.lenslink.android;

import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.*;
import android.widget.*;
import java.util.function.Consumer;

/** The same phone-width picker is used for setup and for controls over the preview. */
final class ChoiceSheet {
    final CameraUi ui;
    final Dialog dialog;
    final boolean grouped;
    final LinearLayout rows;
    final TextView heading, back;

    ChoiceSheet(CameraUi ui) {
        this(ui,false);
    }
    ChoiceSheet(CameraUi ui,boolean grouped) {
        this.ui=ui;this.grouped=grouped;
        dialog=new Dialog(ui.a);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        FrameLayout surface=new FrameLayout(ui.a) {
            @Override protected void onMeasure(int widthSpec,int heightSpec) {
                int maxWidth=Math.min(MeasureSpec.getSize(widthSpec),ui.dp(550));
                int maxHeight=Math.round(MeasureSpec.getSize(heightSpec)*(grouped?.94f:.88f));
                super.onMeasure(MeasureSpec.makeMeasureSpec(maxWidth,MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(maxHeight,grouped?MeasureSpec.EXACTLY:MeasureSpec.AT_MOST));
            }
        };
        LinearLayout page=ui.column();
        android.graphics.drawable.GradientDrawable panel=ui.shape(ui.background,grouped?34:22);
        if(grouped){int r=ui.dp(34);panel.setCornerRadii(new float[]{r,r,r,r,0,0,0,0});}
        page.setBackground(panel);
        page.setPadding(ui.dp(grouped?20:14),ui.dp(grouped?14:8),ui.dp(grouped?20:14),ui.dp(12));
        surface.addView(page);
        LinearLayout header=new LinearLayout(ui.a);
        header.setGravity(Gravity.CENTER_VERTICAL);
        page.addView(header);
        back=ui.text("‹",26,CameraUi.BLUE,false);
        back.setContentDescription(ui.t("Back"));
        back.setGravity(Gravity.CENTER);
        header.addView(back,new LinearLayout.LayoutParams(ui.dp(48),ui.dp(48)));
        heading=ui.text("",20,ui.ink,true);
        heading.setGravity(Gravity.CENTER);
        heading.setAccessibilityHeading(true);
        header.addView(heading,new LinearLayout.LayoutParams(0,-2,1));
        TextView done=ui.text(ui.t("Done"),17,CameraUi.BLUE,true);
        done.setGravity(Gravity.CENTER);
        done.setMinWidth(ui.dp(48));
        done.setMinHeight(ui.dp(48));
        if(grouped){
            done.setBackground(ui.shape(ui.card,25));done.setMinWidth(ui.dp(64));done.setMinHeight(ui.dp(44));
            done.setTextSize(17);heading.setTextSize(17);back.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(64),ui.dp(48)));
        }
        header.addView(done);
        ui.action(done,dialog::dismiss);
        ScrollView scroll=new ScrollView(ui.a);
        page.addView(scroll,new LinearLayout.LayoutParams(-1,-2));
        rows=ui.column();
        if(!grouped)rows.setBackground(ui.shape(ui.card,14));
        scroll.addView(rows);
        dialog.setContentView(surface);
        Window window=dialog.getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setGravity(Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);
        window.setLayout(-2,-2);
    }

    void page(String title,Runnable up) {
        heading.setText(ui.t(title));
        rows.removeAllViews();
        ((ScrollView)rows.getParent()).scrollTo(0,0);
        back.setVisibility(up==null?View.INVISIBLE:View.VISIBLE);
        if(up!=null)ui.action(back,up);
    }

    void row(String title,String detail,boolean selected,Runnable tap) {
        if(rows.getChildCount()>0)ui.divider(rows);
        LinearLayout line=new LinearLayout(ui.a);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setMinimumHeight(ui.dp(49));
        line.setPadding(ui.dp(14),ui.dp(6),ui.dp(14),ui.dp(6));
        rows.addView(line);
        TextView label=ui.text(ui.optionLabel(title),16,selected?CameraUi.BLUE:ui.ink,selected);
        line.addView(label,new LinearLayout.LayoutParams(0,-2,1));
        if(!detail.isEmpty() || selected) {
            TextView value=ui.text(selected?"✓":detail,15,selected?CameraUi.BLUE:ui.secondary,false);
            value.setPadding(ui.dp(8),0,0,0);
            line.addView(value);
        }
        line.setSelected(selected);
        ui.action(line,tap);
    }

    void options(String title,String[] items,String current,Runnable up,Consumer<String> pick) {
        page(title,up);
        for(String item:items)row(item,"",item.equals(current),()->{
            pick.accept(item);
            if(up==null)dialog.dismiss();
            else up.run();
        });
    }

    void show(){
        dialog.show();
        if(grouped)dialog.getWindow().setLayout(Math.min(ui.root.getWidth(),ui.dp(550)),WindowManager.LayoutParams.WRAP_CONTENT);
    }
}
