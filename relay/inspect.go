package main

import (
	"encoding/json"
	"fmt"
	"strings"
)

const maxStoredString = 20_000

// sanitize keeps a request's learner-facing content and drops what must not or need not be
// stored: inline audio/images, and oversized strings (e.g. base64 that slipped through).
func sanitize(value any) any {
	switch typed := value.(type) {
	case map[string]any:
		out := make(map[string]any, len(typed))
		for key, item := range typed {
			if (key == "inlineData" || key == "inline_data" || key == "input_audio") && item != nil {
				out[key] = "<媒体内容未保存>"
				continue
			}
			out[key] = sanitize(item)
		}
		return out
	case []any:
		out := make([]any, len(typed))
		for index, item := range typed {
			out[index] = sanitize(item)
		}
		return out
	case string:
		if len(typed) > maxStoredString {
			return fmt.Sprintf("<内容过长未保存：%d 字符>", len(typed))
		}
		return typed
	}
	return value
}

func marshalStored(value any) json.RawMessage {
	data, err := json.Marshal(sanitize(value))
	if err != nil {
		return nil
	}
	return data
}

func truncate(text string, limit int) string {
	if len(text) <= limit {
		return text
	}
	return text[:limit]
}

func number(value any) int64 {
	if n, ok := value.(float64); ok && n > 0 {
		return int64(n)
	}
	return 0
}

type tokens struct{ input, output, total int64 }

func (t *tokens) add(other tokens) {
	t.input += other.input
	t.output += other.output
	t.total += other.total
}

// geminiUsage reads usageMetadata (thinking counts as output, as Google bills it).
func geminiUsage(metadata map[string]any) tokens {
	input := number(metadata["promptTokenCount"])
	output := number(metadata["candidatesTokenCount"]) + number(metadata["thoughtsTokenCount"]) + number(metadata["responseTokenCount"])
	total := number(metadata["totalTokenCount"])
	if total == 0 {
		total = input + output
	}
	return tokens{input, output, total}
}

func openAIUsage(usageObject map[string]any) tokens {
	input := number(usageObject["prompt_tokens"]) + number(usageObject["input_tokens"])
	output := number(usageObject["completion_tokens"]) + number(usageObject["output_tokens"])
	total := number(usageObject["total_tokens"])
	if total == 0 {
		total = input + output
	}
	return tokens{input, output, total}
}

// geminiTextRequest keeps the conversation contents; the system instruction and schema are the
// app's fixed prompt and would only bloat every row.
func geminiTextRequest(body map[string]any) json.RawMessage {
	return marshalStored(map[string]any{"contents": body["contents"]})
}

func geminiTextResponse(body map[string]any) (string, tokens) {
	var text strings.Builder
	if candidates, ok := body["candidates"].([]any); ok && len(candidates) > 0 {
		candidate, _ := candidates[0].(map[string]any)
		content, _ := candidate["content"].(map[string]any)
		parts, _ := content["parts"].([]any)
		for _, raw := range parts {
			part, _ := raw.(map[string]any)
			if thought, _ := part["thought"].(bool); thought {
				continue
			}
			if value, ok := part["text"].(string); ok {
				text.WriteString(value)
			}
		}
	}
	metadata, _ := body["usageMetadata"].(map[string]any)
	return text.String(), geminiUsage(metadata)
}

func openAIChatRequest(body map[string]any) json.RawMessage {
	var kept []any
	if messages, ok := body["messages"].([]any); ok {
		for _, raw := range messages {
			if message, ok := raw.(map[string]any); ok && message["role"] != "system" && message["role"] != "developer" {
				kept = append(kept, message)
			}
		}
	}
	return marshalStored(map[string]any{"messages": kept})
}

func openAIChatResponse(body map[string]any) (string, tokens) {
	var text string
	if choices, ok := body["choices"].([]any); ok && len(choices) > 0 {
		choice, _ := choices[0].(map[string]any)
		message, _ := choice["message"].(map[string]any)
		text, _ = message["content"].(string)
	}
	usageObject, _ := body["usage"].(map[string]any)
	return text, openAIUsage(usageObject)
}

// transcriptEntry is one line of a voice call: what the learner said, what the partner said,
// text the app sent (kickoff or typed), or a tool call the model made.
type transcriptEntry struct {
	Role   string `json:"role"`
	Text   string `json:"text,omitempty"`
	Source string `json:"source,omitempty"`
	Name   string `json:"name,omitempty"`
	Args   any    `json:"args,omitempty"`
	open   bool
}

// liveSession accumulates a voice call's subtitles, tool calls and usage from the frames that
// pass through. Audio frames are inspected only for their type and never kept.
type liveSession struct {
	provider string
	setup    map[string]any
	entries  []*transcriptEntry
	usage    tokens
}

func (s *liveSession) append(role, text, source string, streaming bool) {
	if text == "" {
		return
	}
	if streaming && len(s.entries) > 0 {
		last := s.entries[len(s.entries)-1]
		if last.open && last.Role == role {
			last.Text += text
			return
		}
	}
	s.closeOpen()
	if len(s.entries) < 2000 {
		s.entries = append(s.entries, &transcriptEntry{Role: role, Text: truncate(text, maxStoredString), Source: source, open: streaming})
	}
}

func (s *liveSession) closeOpen() {
	for _, entry := range s.entries {
		entry.open = false
	}
}

func (s *liveSession) tool(name string, args any) {
	s.closeOpen()
	if len(s.entries) < 2000 {
		s.entries = append(s.entries, &transcriptEntry{Role: "tool", Name: name, Args: sanitize(args)})
	}
}

func (s *liveSession) transcript() json.RawMessage {
	if len(s.entries) == 0 {
		return nil
	}
	data, _ := json.Marshal(s.entries)
	return data
}

func (s *liveSession) request() json.RawMessage {
	if s.setup == nil {
		return nil
	}
	return marshalStored(s.setup)
}

// clientFrame inspects a frame the app sent. Returns the model name once known.
func (s *liveSession) clientFrame(data []byte) {
	if len(data) > 0 && data[0] != '{' {
		return
	}
	var frame map[string]any
	if json.Unmarshal(data, &frame) != nil {
		return
	}
	if s.provider == "gemini" {
		if setup, ok := frame["setup"].(map[string]any); ok {
			s.setup = setup
		}
		if content, ok := frame["clientContent"].(map[string]any); ok {
			turns, _ := content["turns"].([]any)
			for _, raw := range turns {
				turn, _ := raw.(map[string]any)
				parts, _ := turn["parts"].([]any)
				for _, rawPart := range parts {
					part, _ := rawPart.(map[string]any)
					if text, ok := part["text"].(string); ok {
						s.append("user", text, "text", false)
					}
				}
			}
		}
		return
	}
	switch frame["type"] {
	case "session.update":
		if session, ok := frame["session"].(map[string]any); ok {
			s.setup = session
		}
	case "conversation.item.create":
		item, _ := frame["item"].(map[string]any)
		if item["type"] == "message" && item["role"] == "user" {
			content, _ := item["content"].([]any)
			for _, raw := range content {
				part, _ := raw.(map[string]any)
				if text, ok := part["text"].(string); ok {
					s.append("user", text, "text", false)
				}
			}
		}
	}
}

// serverFrame inspects a frame from the model. Returns true when usage changed.
func (s *liveSession) serverFrame(data []byte) bool {
	var frame map[string]any
	if json.Unmarshal(data, &frame) != nil {
		return false
	}
	if s.provider == "gemini" {
		changed := false
		if content, ok := frame["serverContent"].(map[string]any); ok {
			if input, ok := content["inputTranscription"].(map[string]any); ok {
				text, _ := input["text"].(string)
				s.append("user", text, "speech", true)
			}
			if output, ok := content["outputTranscription"].(map[string]any); ok {
				text, _ := output["text"].(string)
				s.append("partner", text, "speech", true)
			}
			if done, _ := content["turnComplete"].(bool); done {
				s.closeOpen()
			}
		}
		if call, ok := frame["toolCall"].(map[string]any); ok {
			calls, _ := call["functionCalls"].([]any)
			for _, raw := range calls {
				fn, _ := raw.(map[string]any)
				name, _ := fn["name"].(string)
				s.tool(name, fn["args"])
			}
		}
		if metadata, ok := frame["usageMetadata"].(map[string]any); ok {
			s.usage.add(geminiUsage(metadata))
			changed = true
		}
		return changed
	}
	switch frame["type"] {
	case "conversation.item.input_audio_transcription.completed":
		text, _ := frame["transcript"].(string)
		s.append("user", strings.TrimSpace(text), "speech", false)
	case "response.output_audio_transcript.done", "response.audio_transcript.done":
		text, _ := frame["transcript"].(string)
		s.append("partner", text, "speech", false)
	case "response.function_call_arguments.done":
		name, _ := frame["name"].(string)
		var args any
		if raw, ok := frame["arguments"].(string); ok && json.Unmarshal([]byte(raw), &args) != nil {
			args = raw
		}
		s.tool(name, args)
	case "response.done":
		response, _ := frame["response"].(map[string]any)
		if usageObject, ok := response["usage"].(map[string]any); ok {
			s.usage.add(openAIUsage(usageObject))
			return true
		}
	}
	return false
}
