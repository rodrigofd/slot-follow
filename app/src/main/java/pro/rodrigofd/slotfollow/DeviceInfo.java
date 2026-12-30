package pro.rodrigofd.slotfollow;

/** What the screen and the reports show about one paired device. */
record DeviceInfo(String address, String name, boolean isKeyboard, State state)
{
  enum State
  {
    AWAY(R.string.state_away),
    CONNECTING(R.string.state_connecting),
    HERE(R.string.state_here),
    UNSUPPORTED(R.string.state_unsupported);

    final int label;

    State(int label)
    {
      this.label = label;
    }
  }

  /** Enough of the address to tell two devices apart, without identifying them. */
  String shortAddress()
  {
    return "…" + address.substring(address.length() - 5);
  }
}
