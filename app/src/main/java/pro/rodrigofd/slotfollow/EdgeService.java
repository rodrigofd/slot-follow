package pro.rodrigofd.slotfollow;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.Intent;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import java.util.EnumMap;
import java.util.Map;

/**
 * Notices the mouse being pushed against a border of the display while Left Ctrl is held.
 *
 * It lays an invisible strip, one pixel thick, along each border that has a slot. Only an accessibility
 * service may do that above the status bar. It asks for no other accessibility rights: it cannot read the
 * screen or see key presses. Mouse movements themselves say whether Ctrl is held.
 */
public class EdgeService extends AccessibilityService
{
  /** Pixels of push needed. Less would react to a brush. */
  private static final float PUSH_NEEDED = 40;
  private static final long PUSH_PAUSE_MS = 250;
  private static final long COOLDOWN_MS = 1000;
  private static final int LOGITECH = 0x046D;

  private static volatile EdgeService instance;

  private final Handler handler = new Handler(Looper.getMainLooper());
  private final Map<Edge, View> strips = new EnumMap<>(Edge.class);
  private Edge pushing;
  private float push;
  private long lastPush;
  private long quietUntil;

  static boolean isRunning()
  {
    return instance != null;
  }

  /** Call when the devices or the settings have changed. */
  static void update()
  {
    EdgeService service = instance;
    if (service != null)
    {
      service.handler.post(service::placeStrips);
    }
  }

  @Override
  protected void onServiceConnected()
  {
    ActivityLog.open(this);
    ActivityLog.add("Border service on");
    instance = this;
    FollowService.start(this);
    placeStrips();
  }

  @Override
  public boolean onUnbind(Intent intent)
  {
    instance = null;
    for (Edge edge : Edge.values())
    {
      removeStrip(edge);
    }
    ActivityLog.add("Border service off");
    return super.onUnbind(intent);
  }

  @Override
  public void onAccessibilityEvent(AccessibilityEvent event)
  {
  }

  @Override
  public void onInterrupt()
  {
  }

  /** Strips exist only while a mouse is connected, so they never get in the way of fingers otherwise. */
  private void placeStrips()
  {
    boolean hasMouse = instance != null && FollowService.hasMouseHere();
    for (Edge edge : Edge.values())
    {
      boolean wanted = hasMouse && Settings.slotBehind(this, edge) > 0;
      if (wanted && !strips.containsKey(edge))
      {
        addStrip(edge);
      }
      else if (!wanted)
      {
        removeStrip(edge);
      }
    }
  }

  private void addStrip(Edge edge)
  {
    WindowManager.LayoutParams layout = new WindowManager.LayoutParams(
      edge.isHorizontal() ? WindowManager.LayoutParams.MATCH_PARENT : 1,
      edge.isHorizontal() ? 1 : WindowManager.LayoutParams.MATCH_PARENT,
      WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
      WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
      PixelFormat.TRANSPARENT);
    layout.gravity = edge.gravity;
    layout.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
    layout.setFitInsetsTypes(0);
    layout.setTitle("Slot Follow " + edge);

    View strip = new View(this);
    strip.setOnHoverListener((view, event) ->
    {
      onHover(edge, event);
      return true;
    });
    getSystemService(WindowManager.class).addView(strip, layout);
    strips.put(edge, strip);
  }

  private void removeStrip(Edge edge)
  {
    View strip = strips.remove(edge);
    if (strip != null)
    {
      getSystemService(WindowManager.class).removeView(strip);
    }
  }

  private void onHover(Edge edge, MotionEvent event)
  {
    long now = SystemClock.elapsedRealtime();
    boolean isHeld = (event.getMetaState() & KeyEvent.META_CTRL_LEFT_ON) != 0;
    if (!isHeld || now < quietUntil || !isLogitechMouse(event)
      || event.getActionMasked() == MotionEvent.ACTION_HOVER_EXIT)
    {
      pushing = null;
      return;
    }
    if (edge != pushing || now - lastPush > PUSH_PAUSE_MS)
    {
      push = 0;
    }
    pushing = edge;
    lastPush = now;
    for (int i = 0; i < event.getHistorySize(); i++)
    {
      push += edge.push(event.getHistoricalAxisValue(MotionEvent.AXIS_RELATIVE_X, i),
        event.getHistoricalAxisValue(MotionEvent.AXIS_RELATIVE_Y, i));
    }
    push += edge.push(event.getAxisValue(MotionEvent.AXIS_RELATIVE_X), event.getAxisValue(MotionEvent.AXIS_RELATIVE_Y));
    if (push >= PUSH_NEEDED)
    {
      quietUntil = now + COOLDOWN_MS;
      pushing = null;
      FollowService.switchFrom(edge, Settings.slotBehind(this, edge), event.getDevice().getName());
    }
  }

  private static boolean isLogitechMouse(MotionEvent event)
  {
    InputDevice device = event.getDevice();
    return event.isFromSource(InputDevice.SOURCE_MOUSE) && device != null && device.getVendorId() == LOGITECH;
  }

  static boolean isEnabled(Context context)
  {
    String enabled = android.provider.Settings.Secure.getString(context.getContentResolver(),
      android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
    return enabled != null && enabled.contains(context.getPackageName() + "/");
  }
}
