package dev.sage.rtxmirror;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.telephony.TelephonyManager;

/** Android's phone state alert. Works even if the app was asleep; gives the caller's number (needs Call log permission). */
public class CallReceiver extends BroadcastReceiver {
    @Override @SuppressWarnings("deprecation")
    public void onReceive(Context c, Intent i) {
        if (!TelephonyManager.ACTION_PHONE_STATE_CHANGED.equals(i.getAction())) return;
        Calls.init(c);
        String st = i.getStringExtra(TelephonyManager.EXTRA_STATE);
        String num = i.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER);
        int s = TelephonyManager.EXTRA_STATE_RINGING.equals(st) ? TelephonyManager.CALL_STATE_RINGING
                : TelephonyManager.EXTRA_STATE_OFFHOOK.equals(st) ? TelephonyManager.CALL_STATE_OFFHOOK : TelephonyManager.CALL_STATE_IDLE;
        Calls.onPhoneState(s, num, "phone alert");
    }
}
