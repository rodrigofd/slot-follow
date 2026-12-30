package pro.rodrigofd.slotfollow;

import android.annotation.SuppressLint;
import android.view.Gravity;

/** A border of the display. */
@SuppressLint("RtlHardcoded") // These are physical borders, whatever the language.
enum Edge
{
  TOP(R.id.edge_top, R.string.edge_top, Gravity.TOP, 0, -1),
  BOTTOM(R.id.edge_bottom, R.string.edge_bottom, Gravity.BOTTOM, 0, 1),
  LEFT(R.id.edge_left, R.string.edge_left, Gravity.LEFT, -1, 0),
  RIGHT(R.id.edge_right, R.string.edge_right, Gravity.RIGHT, 1, 0);

  final int view;
  final int label;
  final int gravity;
  /** Direction of a movement into this border. */
  private final int x;
  private final int y;

  Edge(int view, int label, int gravity, int x, int y)
  {
    this.view = view;
    this.label = label;
    this.gravity = gravity;
    this.x = x;
    this.y = y;
  }

  boolean isHorizontal()
  {
    return x == 0;
  }

  /** How far a movement goes into this border, or 0 if it mostly goes elsewhere. */
  float push(float dx, float dy)
  {
    float into = dx * x + dy * y;
    float along = Math.abs(isHorizontal() ? dx : dy);
    return into > 0 && into >= along ? into : 0;
  }
}
