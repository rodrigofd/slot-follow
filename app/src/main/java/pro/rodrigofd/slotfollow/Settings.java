package pro.rodrigofd.slotfollow;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.Collection;

/** The user's choices. */
final class Settings
{
  private static final String FILE = "settings";
  private static final String FOLLOWER = "follower:";
  private static final String EDGE = "edge:";
  private static final String EDGES_TAKE_KEYBOARD = "edgesTakeKeyboard";
  private static final String DETAILED_LOG = "detailedLog";
  private static final String NOBODY = "";

  private Settings()
  {
  }

  private static SharedPreferences open(Context context)
  {
    return context.getSharedPreferences(FILE, Context.MODE_PRIVATE);
  }

  /**
   * Address of the mouse that follows this keyboard, or null for none.
   * Until the user chooses, a mouse that is the only one paired is taken.
   */
  static String follower(Context context, String keyboard, Collection<String> mice)
  {
    String chosen = open(context).getString(FOLLOWER + keyboard, null);
    if (chosen == null)
    {
      return mice.size() == 1 ? mice.iterator().next() : null;
    }
    return mice.contains(chosen) ? chosen : null;
  }

  /** @param mouse address, or null for none */
  static void setFollower(Context context, String keyboard, String mouse)
  {
    open(context).edit().putString(FOLLOWER + keyboard, mouse == null ? NOBODY : mouse).apply();
  }

  /** Easy-Switch slot (1 to 3) behind a border of the display, or 0 for none. */
  static int slotBehind(Context context, Edge edge)
  {
    return open(context).getInt(EDGE + edge, 0);
  }

  static void setSlotBehind(Context context, Edge edge, int slot)
  {
    open(context).edit().putInt(EDGE + edge, slot).apply();
    EdgeService.update();
  }

  static boolean hasEdges(Context context)
  {
    for (Edge edge : Edge.values())
    {
      if (slotBehind(context, edge) > 0)
      {
        return true;
      }
    }
    return false;
  }

  /** Whether a keyboard goes along when its mouse is pushed against a border. */
  static boolean edgesTakeKeyboard(Context context)
  {
    return open(context).getBoolean(EDGES_TAKE_KEYBOARD, true);
  }

  static void setEdgesTakeKeyboard(Context context, boolean value)
  {
    open(context).edit().putBoolean(EDGES_TAKE_KEYBOARD, value).apply();
  }

  static boolean isDetailedLog(Context context)
  {
    return open(context).getBoolean(DETAILED_LOG, false);
  }

  static void setDetailedLog(Context context, boolean value)
  {
    open(context).edit().putBoolean(DETAILED_LOG, value).apply();
    ActivityLog.setDetailed(value);
  }
}
