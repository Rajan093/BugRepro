package io.example.library;

import java.util.ArrayList;
import java.util.List;

/** Test double that records every message instead of sending it. */
class RecordingNotifier implements Notifier {
    final List<String> sent = new ArrayList<>();

    @Override
    public void notifyMember(Member member, String message) {
        sent.add(member.getId() + ": " + message);
    }
}
