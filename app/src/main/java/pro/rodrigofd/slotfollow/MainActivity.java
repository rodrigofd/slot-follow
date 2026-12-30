package pro.rodrigofd.slotfollow;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.stream.Collectors;

/** Choose which mouse follows which keyboard, and see what happened. */
public class MainActivity extends Activity
{
  private static final long REFRESH_MS = 500;
  private static final int LOG_LINES = 40;
  private static final int MAX_WIDTH_DP = 720;

  private final Handler handler = new Handler(Looper.getMainLooper());
  private List<DeviceInfo> shownDevices;
  private int shownLog = -1;

  private final Runnable refresh = new Runnable()
  {
    @Override
    public void run()
    {
      showNotice();
      showDevices();
      showLog();
      handler.postDelayed(this, REFRESH_MS);
    }
  };

  @Override
  protected void onCreate(Bundle state)
  {
    super.onCreate(state);
    ActivityLog.open(this);
    setContentView(R.layout.activity_main);

    float density = getResources().getDisplayMetrics().density;
    int maxWidth = Math.round(MAX_WIDTH_DP * density);
    View column = findViewById(R.id.column);
    findViewById(R.id.scroll).setOnApplyWindowInsetsListener((view, insets) ->
    {
      Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
      view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
      return insets;
    });
    findViewById(R.id.scroll).addOnLayoutChangeListener((view, l, t, r, b, ol, ot, or, ob) ->
    {
      int available = r - l - view.getPaddingLeft() - view.getPaddingRight();
      int width = available > maxWidth ? maxWidth : ViewGroup.LayoutParams.MATCH_PARENT;
      if (column.getLayoutParams().width != width)
      {
        column.getLayoutParams().width = width;
        column.post(column::requestLayout);
      }
    });

    Switch detailed = findViewById(R.id.detailed);
    detailed.setChecked(Settings.isDetailedLog(this));
    detailed.setOnCheckedChangeListener((view, checked) -> Settings.setDetailedLog(this, checked));
    showEdges();
    findViewById(R.id.share).setOnClickListener(view -> shareReport());
    findViewById(R.id.source).setOnClickListener(view -> openPage(R.string.source_url));
    findViewById(R.id.author).setOnClickListener(view -> openPage(R.string.author_url));
    String[] brags = getResources().getStringArray(R.array.brags);
    ((TextView) findViewById(R.id.brag)).setText(brags[new Random().nextInt(brags.length)]);
    ((TextView) findViewById(R.id.version)).setText(getString(R.string.version, Report.version(this)));

    if (state == null && !Report.hasPermission(this))
    {
      askPermissions();
    }
  }

  @Override
  public void onRequestPermissionsResult(int code, String[] permissions, int[] results)
  {
    FollowService.start(this);
  }

  @Override
  protected void onResume()
  {
    super.onResume();
    FollowService.start(this);
    handler.post(refresh);
  }

  @Override
  protected void onPause()
  {
    handler.removeCallbacks(refresh);
    super.onPause();
  }

  private void askPermissions()
  {
    requestPermissions(new String[]
    {
      Manifest.permission.BLUETOOTH_CONNECT,
      Manifest.permission.POST_NOTIFICATIONS
    }, 0);
  }

  /** Shows the first thing that keeps the app from working, with the button that fixes it. */
  private void showNotice()
  {
    BluetoothAdapter adapter = getSystemService(BluetoothManager.class).getAdapter();
    if (!Report.hasPermission(this))
    {
      // Once refused twice, Android no longer asks, so the way left is the app's settings page.
      boolean canAsk = shouldShowRequestPermissionRationale(Manifest.permission.BLUETOOTH_CONNECT);
      showNotice(R.string.need_permission, R.string.allow, view ->
      {
        if (canAsk)
        {
          askPermissions();
        }
        else
        {
          startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri()));
        }
      });
    }
    else if (adapter == null || !adapter.isEnabled())
    {
      showNotice(R.string.need_bluetooth, R.string.bluetooth_settings, view -> openBluetoothSettings());
    }
    else if (!Report.isExempt(this))
    {
      showNotice(R.string.need_battery, R.string.keep_running, view -> askBatteryExemption());
    }
    else if (FollowService.isRunning() && FollowService.devices().stream().noneMatch(DeviceInfo::isKeyboard))
    {
      showNotice(R.string.no_keyboards_help, R.string.bluetooth_settings, view -> openBluetoothSettings());
    }
    else if (Settings.hasEdges(this) && !EdgeService.isEnabled(this))
    {
      showNotice(R.string.need_edge_service, R.string.allow,
        view -> startActivity(new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)));
    }
    else
    {
      findViewById(R.id.notice).setVisibility(View.GONE);
    }
  }

  private void showNotice(int text, int action, View.OnClickListener onClick)
  {
    findViewById(R.id.notice).setVisibility(View.VISIBLE);
    ((TextView) findViewById(R.id.notice_text)).setText(text);
    Button button = findViewById(R.id.notice_button);
    button.setText(action);
    button.setOnClickListener(onClick);
  }

  private void openBluetoothSettings()
  {
    startActivity(new Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS));
  }

  @SuppressLint("BatteryLife") // The follow-up must arrive within milliseconds, so the service cannot be put to sleep.
  private void askBatteryExemption()
  {
    startActivity(new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, packageUri()));
  }

  private void openPage(int url)
  {
    try
    {
      startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(getString(url))));
    }
    catch (ActivityNotFoundException error)
    {
      ActivityLog.add("No browser to open " + getString(url));
    }
  }

  private Uri packageUri()
  {
    return Uri.fromParts("package", getPackageName(), null);
  }

  private void showEdges()
  {
    String[] slots = getResources().getStringArray(R.array.edge_slots);
    for (Edge edge : Edge.values())
    {
      Spinner choice = findViewById(edge.view);
      ArrayAdapter<String> adapter = new ArrayAdapter<>(this, R.layout.edge_choice, slots);
      adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
      choice.setAdapter(adapter);
      choice.setContentDescription(getString(edge.label));
      choice.setSelection(Settings.slotBehind(this, edge), false);
      choice.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener()
      {
        @Override
        public void onItemSelected(AdapterView<?> parent, View view, int slot, long id)
        {
          if (slot != Settings.slotBehind(MainActivity.this, edge))
          {
            Settings.setSlotBehind(MainActivity.this, edge, slot);
            ActivityLog.add(edge + " border set to " + slots[slot]);
          }
        }

        @Override
        public void onNothingSelected(AdapterView<?> parent)
        {
        }
      });
    }
    Switch keyboard = findViewById(R.id.edges_keyboard);
    keyboard.setChecked(Settings.edgesTakeKeyboard(this));
    keyboard.setOnCheckedChangeListener((view, checked) -> Settings.setEdgesTakeKeyboard(this, checked));
  }

  private void showDevices()
  {
    List<DeviceInfo> devices = FollowService.devices();
    if (devices.equals(shownDevices))
    {
      return;
    }
    shownDevices = devices;
    ViewGroup list = findViewById(R.id.keyboards);
    list.removeAllViews();
    for (DeviceInfo device : devices)
    {
      if (device.isKeyboard())
      {
        list.addView(keyboardCard(device, list));
      }
    }
  }

  private View keyboardCard(DeviceInfo keyboard, ViewGroup parent)
  {
    View card = getLayoutInflater().inflate(R.layout.keyboard_card, parent, false);
    TextView title = card.findViewById(R.id.keyboard);
    title.setText(describe(keyboard));
    title.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_keyboard, 0, 0, 0);

    RadioGroup group = card.findViewById(R.id.mice);
    if (keyboard.state() == DeviceInfo.State.UNSUPPORTED)
    {
      card.findViewById(R.id.label).setVisibility(View.GONE);
      group.setVisibility(View.GONE);
      return card;
    }
    String follower = Settings.follower(this, keyboard.address(), FollowService.mice());
    for (DeviceInfo mouse : shownDevices)
    {
      if (!mouse.isKeyboard())
      {
        RadioButton choice = addChoice(group, describe(mouse), R.drawable.ic_mouse, keyboard, mouse.address());
        choice.setEnabled(mouse.state() != DeviceInfo.State.UNSUPPORTED);
        choice.setChecked(mouse.address().equals(follower));
      }
    }
    addChoice(group, getString(R.string.nobody), R.drawable.ic_none, keyboard, null).setChecked(follower == null);
    return card;
  }

  private RadioButton addChoice(RadioGroup group, CharSequence text, int icon, DeviceInfo keyboard, String mouse)
  {
    RadioButton choice = (RadioButton) getLayoutInflater().inflate(R.layout.mouse_choice, group, false);
    choice.setId(View.generateViewId());
    choice.setText(text);
    choice.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0);
    choice.setOnClickListener(view ->
    {
      Settings.setFollower(this, keyboard.address(), mouse);
      ActivityLog.add(keyboard.name() + ": mouse set to " + text.toString().lines().findFirst().orElse(""));
    });
    group.addView(choice);
    return choice;
  }

  /** Name, and the state in smaller type below it. */
  private CharSequence describe(DeviceInfo device)
  {
    boolean sameName = shownDevices.stream().filter(other -> other.name().equals(device.name())).count() > 1;
    SpannableStringBuilder text = new SpannableStringBuilder(device.name());
    if (sameName)
    {
      text.append(" (").append(device.shortAddress()).append(')');
    }
    int start = text.append('\n').length();
    text.append(getString(device.state().label));
    int color = getColor(device.state() == DeviceInfo.State.HERE ? R.color.ready : R.color.ink_soft);
    text.setSpan(new ForegroundColorSpan(color), start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    text.setSpan(new RelativeSizeSpan(0.8f), start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    return text;
  }

  private void showLog()
  {
    int revision = ActivityLog.revision();
    TextView log = findViewById(R.id.log);
    if (revision != shownLog && !log.hasSelection())
    {
      shownLog = revision;
      // Entries start with a date. The rest are stack traces, which only the report needs.
      List<String> lines = ActivityLog.tail(LOG_LINES).lines()
        .filter(line -> !line.isEmpty() && Character.isDigit(line.charAt(0)))
        .collect(Collectors.toCollection(ArrayList::new));
      Collections.reverse(lines);
      log.setText(String.join("\n", lines));
    }
  }

  private void shareReport()
  {
    Intent send = new Intent(Intent.ACTION_SEND)
      .setType("text/plain")
      .putExtra(Intent.EXTRA_SUBJECT, getString(R.string.app_name) + " report")
      .putExtra(Intent.EXTRA_TEXT, Report.create(this));
    startActivity(Intent.createChooser(send, getString(R.string.share_report)));
  }
}
