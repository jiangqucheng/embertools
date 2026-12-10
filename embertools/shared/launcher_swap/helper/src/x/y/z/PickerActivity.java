package x.y.z;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.DialogInterface;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.provider.Settings;
import android.text.InputType;
import android.text.method.PasswordTransformationMethod;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

/**
 * Pick which app the Home button opens. Lists every installed app that
 * registered a Home screen, and the stock Amazon launcher. Every switch asks
 * for the password (Lock), which has to be set before the first switch.
 *
 * The notification's switch action, and ADB with
 *   am start -n <helper>/<helper>.PickerActivity --es pick <pkg>/<activity>
 * open the same password prompt for that one launcher. `apply --launcher`
 * over ADB (TARGET_FILE) is the only way to change the target without it.
 *
 * Each time it comes to the front it checks that the redirect is still set up
 * (Health): if a Fire OS update reset it, it puts it back when it may, and
 * otherwise says what to do.
 */
public class PickerActivity extends Activity {
    static final String EXTRA_PICK = "pick";
    /** Boolean: turn "keep in front" on (no password) or off (password). */
    static final String EXTRA_KEEP = "keep_front";

    /** A list row: an app's Home screen, the stock launcher, "keep in front",
     *  or the password row. */
    private static final int ROW_APP = 0, ROW_FIRE = 1, ROW_KEEP = 2, ROW_PASSWORD = 3;

    /** Give the system time to bind the service (after a repair, or after the
     *  user switched it on in Settings and came back) before judging it. */
    private static final long CHECK_DELAY_MS = 600, AFTER_REPAIR_MS = 2500;

    private final Handler handler = new Handler();
    private AlertDialog guide;
    private boolean repaired;

    private final Runnable check = new Runnable() {
        public void run() { checkHealth(); }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        String pick = getIntent().getStringExtra(EXTRA_PICK);
        if (pick != null) {
            ComponentName cn = ComponentName.unflattenFromString(pick);
            if (cn == null || !Targets.installed(this, cn)) {
                finish();
                return;
            }
            setTitle(getString(R.string.switch_to, Targets.label(this, cn)));
            setContentView(new View(this));
            switchTo(cn);
            return;
        }
        if (getIntent().hasExtra(EXTRA_KEEP)) {
            setTitle(R.string.keep_title);
            setContentView(new View(this));
            setKeepFront(getIntent().getBooleanExtra(EXTRA_KEEP, false));
            return;
        }
        setTitle(R.string.picker_title);

        final List<ResolveInfo> apps = Targets.homeApps(this);
        final ComponentName cur = Targets.current(this);
        final PackageManager pm = getPackageManager();
        final boolean fireInstalled = Targets.installed(this, Targets.FIRE);
        final boolean keepRow = cur != null;
        final boolean keepOn = Targets.keepFront(this);
        final int extra = 1 + (fireInstalled ? 1 : 0) + (keepRow ? 1 : 0);

        ListView list = new ListView(this);
        list.setAdapter(new BaseAdapter() {
            public int getCount() { return apps.size() + extra; }
            public Object getItem(int i) { return i; }
            public long getItemId(int i) { return i; }
            int kind(int i) {
                if (i < apps.size()) return ROW_APP;
                int j = i - apps.size();
                if (fireInstalled && j-- == 0) return ROW_FIRE;
                if (keepRow && j == 0) return ROW_KEEP;
                return ROW_PASSWORD;
            }
            public View getView(int i, View convert, ViewGroup parent) {
                LinearLayout row = new LinearLayout(PickerActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                int pad = dp(16);
                row.setPadding(pad, dp(12), pad, dp(12));

                Drawable d = null;
                String text;
                switch (kind(i)) {
                    case ROW_APP: {
                        ResolveInfo ri = apps.get(i);
                        d = ri.loadIcon(pm);
                        String label = ri.loadLabel(pm).toString();
                        text = component(ri).equals(cur) ? getString(R.string.picker_current, label) : label;
                        break;
                    }
                    case ROW_FIRE: {
                        try { d = pm.getActivityIcon(Targets.FIRE); } catch (Exception ignored) { }
                        String label = getString(R.string.fire_row);
                        text = Targets.isStock(cur) ? getString(R.string.picker_current, label) : label;
                        break;
                    }
                    case ROW_KEEP:
                        text = getString(keepOn ? R.string.keep_row_on : R.string.keep_row_off,
                                Targets.label(PickerActivity.this, cur));
                        break;
                    default:
                        text = getString(Lock.isSet(PickerActivity.this)
                                ? R.string.change_password : R.string.set_password);
                }
                ImageView icon = new ImageView(PickerActivity.this);
                icon.setImageDrawable(d);
                row.addView(icon, new LinearLayout.LayoutParams(dp(40), dp(40)));

                TextView tv = new TextView(PickerActivity.this);
                tv.setText(text);
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
                tv.setPadding(pad, 0, 0, 0);
                row.addView(tv);
                return row;
            }
        });
        // No lambdas: the helper is compiled against android.jar alone, which
        // has no LambdaMetafactory.
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            public void onItemClick(AdapterView<?> parent, View view, int i, long id) {
                int j = i - apps.size();
                if (i < apps.size()) {
                    switchTo(component(apps.get(i)));
                } else if (fireInstalled && j-- == 0) {
                    switchTo(Targets.FIRE);
                } else if (keepRow && j == 0) {
                    setKeepFront(!keepOn);
                } else {
                    changePassword();
                }
            }
        });
        setContentView(list);
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.postDelayed(check, CHECK_DELAY_MS);
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(check);
        super.onPause();
    }

    /** Repair the redirect once per visit if it may; if that is not possible
     *  or did not take, show what is off and how to fix it. */
    private void checkHealth() {
        if (guide != null) {
            guide.dismiss();
            guide = null;
        }
        if (Health.ok(this)) {
            if (repaired) toast(getString(R.string.health_repaired));
            repaired = false;
            return;
        }
        if (!repaired && Health.repair(this, true)) {
            repaired = true;
            handler.postDelayed(check, AFTER_REPAIR_MS);
            return;
        }
        showGuide();
    }

    private void showGuide() {
        final boolean redirect = !Health.redirectOk(this);
        String app = getApplicationInfo().loadLabel(getPackageManager()).toString();
        StringBuilder msg = new StringBuilder();
        if (redirect) msg.append(getString(R.string.health_a11y, app)).append("\n\n");
        if (!Health.assistantOk(this)) msg.append(getString(R.string.health_assistant)).append("\n\n");
        msg.append(getString(R.string.health_fix_adb));
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(redirect ? R.string.health_title : R.string.health_title_slow)
                .setMessage(msg.toString())
                .setNegativeButton(R.string.later, null);
        if (redirect) {
            b.setPositiveButton(R.string.open_a11y_settings, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dlg, int which) {
                    try {
                        startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                    } catch (Exception e) {
                        toast(getString(R.string.no_settings));
                    }
                }
            });
        }
        guide = b.show();
    }

    /** Switch Home to `cn` once the password is given (set one first if there is
     *  none). Picking the current target just closes. Giving up closes too. */
    private void switchTo(final ComponentName cn) {
        if (cn.equals(Targets.current(this))) {
            finish();
            return;
        }
        final Runnable done = new Runnable() {
            public void run() {
                choose(PickerActivity.this, cn);
                finish();
            }
        };
        if (!Lock.isSet(this)) {
            toast(getString(R.string.need_password_first));
            askNewPassword(done);
            return;
        }
        askPassword(getString(R.string.enter_password, Targets.label(this, cn)), new Answer() {
            public void got(String pw) {
                if (checkOrComplain(pw)) done.run();
                else finish();
            }
        });
    }

    /** Turn "keep in front" on (needs a password to exist, since turning it
     *  off asks for it) or off (asks for the password). */
    private void setKeepFront(final boolean on) {
        final boolean single = getIntent().hasExtra(EXTRA_KEEP);
        final Runnable done = new Runnable() {
            public void run() {
                Targets.setKeepFront(PickerActivity.this, on);
                RedirectService.targetChanged();
                StatusNotification.show(PickerActivity.this);
                toast(getString(on ? R.string.keep_now_on : R.string.keep_now_off,
                        Targets.label(PickerActivity.this, Targets.current(PickerActivity.this))));
                if (single) finish(); else recreate();
            }
        };
        if (on == Targets.keepFront(this)) {
            if (single) finish();
            return;
        }
        if (on) {
            if (Lock.isSet(this)) {
                done.run();
            } else {
                toast(getString(R.string.need_password_first));
                askNewPassword(done);
            }
            return;
        }
        askPassword(getString(R.string.keep_password), new Answer() {
            public void got(String pw) {
                if (checkOrComplain(pw)) done.run();
                else abort();
            }
        });
    }

    /** Set the password, or change it after the current one is given. */
    private void changePassword() {
        final Runnable refresh = new Runnable() {
            public void run() { recreate(); }
        };
        if (!Lock.isSet(this)) {
            askNewPassword(refresh);
            return;
        }
        askPassword(getString(R.string.current_password), new Answer() {
            public void got(String pw) {
                if (checkOrComplain(pw)) askNewPassword(refresh);
            }
        });
    }

    /** Ask for a new password twice and save it, then run `then`. */
    private void askNewPassword(final Runnable then) {
        askPassword(getString(R.string.new_password, Lock.MIN_LENGTH), new Answer() {
            public void got(final String first) {
                if (first.length() < Lock.MIN_LENGTH) {
                    toast(getString(R.string.too_short, Lock.MIN_LENGTH));
                    abort();
                    return;
                }
                askPassword(getString(R.string.repeat_password), new Answer() {
                    public void got(String second) {
                        if (!first.equals(second)) {
                            toast(getString(R.string.mismatch));
                            abort();
                            return;
                        }
                        Lock.set(PickerActivity.this, first);
                        toast(getString(R.string.password_saved));
                        then.run();
                    }
                });
            }
        });
    }

    private boolean checkOrComplain(String pw) {
        long wait = Lock.lockedSeconds();
        if (wait > 0) {
            toast(getString(R.string.locked_out, (int) wait));
            return false;
        }
        if (Lock.check(this, pw)) return true;
        wait = Lock.lockedSeconds();
        toast(wait > 0 ? getString(R.string.locked_out, (int) wait) : getString(R.string.wrong_password));
        return false;
    }

    private interface Answer { void got(String text); }

    private void askPassword(String title, final Answer answer) {
        final EditText input = new EditText(this);
        // setSingleLine before the password type: it resets the transformation,
        // which would show the password in clear text.
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setTransformationMethod(PasswordTransformationMethod.getInstance());
        FrameLayout box = new FrameLayout(this);
        box.setPadding(dp(24), dp(8), dp(24), 0);
        box.addView(input);
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(box)
                .setOnCancelListener(new DialogInterface.OnCancelListener() {
                    public void onCancel(DialogInterface dlg) { abort(); }
                })
                .setNegativeButton(R.string.cancel, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dlg, int which) { abort(); }
                })
                .setPositiveButton(R.string.ok, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dlg, int which) {
                        answer.got(input.getText().toString());
                    }
                })
                .show();
        input.requestFocus();
    }

    /** A password prompt was given up: opened for one action (notification,
     *  ADB), close; in the full picker, stay on the list. */
    private void abort() {
        if (getIntent().getStringExtra(EXTRA_PICK) != null || getIntent().hasExtra(EXTRA_KEEP)) finish();
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    static ComponentName component(ResolveInfo ri) {
        return new ComponentName(ri.activityInfo.packageName, ri.activityInfo.name);
    }

    /** Make `cn` the Home target, refresh the redirect service and open it. */
    static void choose(Context c, ComponentName cn) {
        Targets.set(c, cn);
        RedirectService.targetChanged();
        StatusNotification.show(c);
        Targets.launch(c, cn);
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }
}
