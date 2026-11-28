package main

import (
	"encoding/json"
	"strings"
	"testing"
)

func TestOpenAIRealtimeSessionTranscriptAndUsage(t *testing.T) {
	s := &liveSession{provider: providerOpenAI}
	s.clientFrame([]byte(`{"type":"session.update","session":{"type":"realtime","instructions":"Play Jordan"}}`))
	s.clientFrame([]byte(`{"type":"input_audio_buffer.append","audio":"AAAA"}`))
	s.clientFrame([]byte(`{"type":"conversation.item.create","item":{"type":"message","role":"user","content":[{"type":"input_text","text":"Begin"}]}}`))
	for _, frame := range []string{
		`{"type":"response.output_audio.delta","delta":"AAAA"}`,
		`{"type":"response.output_audio_transcript.done","transcript":"Hi there."}`,
		`{"type":"conversation.item.input_audio_transcription.completed","transcript":" I need a new flight. "}`,
		`{"type":"response.function_call_arguments.done","call_id":"c1","name":"record_unfamiliar_learning_items","arguments":"{\"items\":[]}"}`,
	} {
		if s.serverFrame([]byte(frame)) {
			t.Fatalf("no usage in %s", frame)
		}
	}
	if !s.serverFrame([]byte(`{"type":"response.done","response":{"usage":{"input_tokens":50,"output_tokens":20,"total_tokens":70}}}`)) {
		t.Fatal("response.done carries usage")
	}
	var entries []transcriptEntry
	_ = json.Unmarshal(s.transcript(), &entries)
	if len(entries) != 4 || entries[0].Text != "Begin" || entries[1].Role != "partner" || entries[2].Text != "I need a new flight." || entries[3].Role != "tool" {
		t.Fatalf("transcript: %s", s.transcript())
	}
	if s.usage.total != 70 || !strings.Contains(string(s.request()), "Play Jordan") || strings.Contains(string(s.transcript()), "AAAA") {
		t.Fatalf("usage %+v request %s", s.usage, s.request())
	}
}

func TestSanitizeDropsMediaAndHugeStrings(t *testing.T) {
	stored := string(marshalStored(map[string]any{
		"parts": []any{map[string]any{"inlineData": map[string]any{"data": "QUJD"}}, map[string]any{"text": strings.Repeat("x", maxStoredString+1)}},
	}))
	if strings.Contains(stored, "QUJD") || strings.Contains(stored, "xxxx") {
		t.Fatalf("media and oversized strings must be dropped: %s", stored)
	}
}
