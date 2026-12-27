package ru.vmeste.app;

import android.content.Context;
import android.view.*;
import android.widget.ListView;
import java.util.function.IntConsumer;

/** Список сообщений, где сдвиг строки влево означает «ответить». */
final class SwipeList extends ListView {
    private final IntConsumer reply;
    private final int slop;
    private float x0, y0;
    private View row;
    private int position;
    private boolean swiping;

    SwipeList(Context c, IntConsumer reply) {
        super(c);
        this.reply = reply;
        slop = ViewConfiguration.get(c).getScaledTouchSlop();
    }

    @Override public boolean dispatchTouchEvent(MotionEvent e) {
        float dx = e.getX() - x0, dy = e.getY() - y0;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                x0 = e.getX();
                y0 = e.getY();
                swiping = false;
                position = pointToPosition((int) x0, (int) y0);
                row = position == INVALID_POSITION ? null : getChildAt(position - getFirstVisiblePosition());
                break;
            case MotionEvent.ACTION_MOVE:
                if (!swiping && row != null && dx < -slop && -dx > Math.abs(dy) * 1.5f) {
                    swiping = true;
                    getParent().requestDisallowInterceptTouchEvent(true);
                    // нажатие на фото или прокрутка уже не должны сработать
                    MotionEvent cancel = MotionEvent.obtain(e);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    super.dispatchTouchEvent(cancel);
                    cancel.recycle();
                }
                if (swiping) {
                    row.setTranslationX(Math.max(Math.min(dx, 0), -Ui.dp(getContext(), 90)));
                    return true;
                }
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (swiping) {
                    swiping = false;
                    row.animate().translationX(0).setDuration(150).start();
                    if (e.getActionMasked() == MotionEvent.ACTION_UP && dx < -Ui.dp(getContext(), 56)) {
                        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                        reply.accept(position);
                    }
                    return true;
                }
                break;
            default:
        }
        return super.dispatchTouchEvent(e);
    }
}
