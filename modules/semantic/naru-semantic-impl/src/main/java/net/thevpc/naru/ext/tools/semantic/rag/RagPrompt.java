package net.thevpc.naru.ext.tools.semantic.rag;

import net.thevpc.naru.api.model.NaruMessage;

import java.util.List;

/** Result of a retrieval-augmented generation step: context, cited chunks and ready messages. */
public record RagPrompt(String query, List<RagHit> hits, String context, List<NaruMessage> messages) {
    public RagPrompt {
        hits = hits == null ? List.of() : List.copyOf(hits);
        messages = messages == null ? List.of() : List.copyOf(messages);
        context = context == null ? "" : context;
    }
}
