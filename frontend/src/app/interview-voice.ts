"use client";

import { useCallback, useEffect, useRef, useState } from "react";

type RecognitionResult = {
  isFinal: boolean;
  0: { transcript: string };
};

type RecognitionEvent = {
  resultIndex: number;
  results: ArrayLike<RecognitionResult>;
};

type BrowserRecognition = {
  lang: string;
  continuous: boolean;
  interimResults: boolean;
  processLocally?: boolean;
  onstart: (() => void) | null;
  onresult: ((event: RecognitionEvent) => void) | null;
  onerror: ((event: { error: string }) => void) | null;
  onend: (() => void) | null;
  start(): void;
  stop(): void;
  abort(): void;
};

type RecognitionConstructor = {
  new (): BrowserRecognition;
  available?(options: { langs: string[]; processLocally: boolean; quality: "dictation" }): Promise<string>;
};

function recognitionConstructor() {
  const browser = window as Window & {
    SpeechRecognition?: RecognitionConstructor;
    webkitSpeechRecognition?: RecognitionConstructor;
  };
  return browser.SpeechRecognition ?? browser.webkitSpeechRecognition;
}

function recognitionMessage(error: string) {
  switch (error) {
    case "not-allowed":
      return "Microphone access was blocked. Allow microphone access for this site and try again.";
    case "service-not-allowed":
      return "The browser blocked its speech recognition service. Try another browser or use system dictation.";
    case "network":
      return "The browser’s speech service could not connect. Try again or use system dictation.";
    case "language-not-supported":
      return "The browser’s speech service does not support your current language.";
    case "audio-capture":
      return "The browser could not capture audio. Check your selected microphone and try again.";
    case "no-speech":
      return "No speech was detected. Check your microphone and speak after Listening appears.";
    case "aborted":
      return "The browser interrupted dictation. Try again or use system dictation.";
    default:
      return "The browser could not transcribe your answer. Try again or use system dictation.";
  }
}

export function useInterviewVoice(turnId: string | undefined, onTranscript: (text: string) => void) {
  const [enabled, setEnabled] = useState(false);
  const [reading, setReading] = useState(false);
  const [mic, setMic] = useState<"idle" | "starting" | "listening" | "finishing">("idle");
  const [message, setMessage] = useState("");
  const utterance = useRef<SpeechSynthesisUtterance | null>(null);
  const recognizer = useRef<BrowserRecognition | null>(null);
  const localLanguage = useRef<string | null>(null);

  const cancelReading = useCallback(() => {
    if (!utterance.current) return;
    utterance.current = null;
    window.speechSynthesis.cancel();
  }, []);

  const release = useCallback(() => {
    cancelReading();
    const active = recognizer.current;
    recognizer.current = null;
    active?.abort();
  }, [cancelReading]);

  useEffect(() => {
    setReading(false);
    setMic("idle");
    setMessage("");
    return release;
  }, [turnId, release]);

  useEffect(() => {
    if (!enabled) return;
    const Recognition = recognitionConstructor();
    if (!Recognition?.available) return;
    let active = true;
    const language = navigator.language || "en";
    void Recognition.available({ langs: [language], processLocally: true, quality: "dictation" })
      .then(status => {
        if (active && status === "available") localLanguage.current = language;
      })
      .catch(() => { /* Keep the browser's normal speech service if local recognition cannot be checked. */ });
    return () => {
      active = false;
      localLanguage.current = null;
    };
  }, [enabled]);

  const canRead = enabled && Boolean(window.speechSynthesis && window.SpeechSynthesisUtterance);
  const canDictate = enabled && Boolean(recognitionConstructor());
  const dictating = mic !== "idle";

  function toggle() {
    if (enabled) {
      release();
      setReading(false);
      setMic("idle");
      setMessage("");
    }
    setEnabled(!enabled);
  }

  function readQuestion(question: string) {
    if (!canRead || recognizer.current) return;
    setMessage("");
    if (utterance.current) {
      cancelReading();
      setReading(false);
      return;
    }
    const next = new SpeechSynthesisUtterance(question);
    const finish = () => {
      if (utterance.current !== next) return false;
      utterance.current = null;
      setReading(false);
      return true;
    };
    next.onend = finish;
    next.onerror = () => {
      if (finish()) setMessage("Question audio is unavailable. You can read the question above.");
    };
    utterance.current = next;
    setReading(true);
    try {
      window.speechSynthesis.speak(next);
    } catch {
      if (finish()) setMessage("Question audio is unavailable. You can read the question above.");
    }
  }

  function beginDictation() {
    if (!enabled || recognizer.current) return;
    const Recognition = recognitionConstructor();
    if (!Recognition) return;
    cancelReading();
    setReading(false);
    setMessage("");
    const active = new Recognition();
    active.lang = navigator.language || "en";
    if (localLanguage.current === active.lang && "processLocally" in active) active.processLocally = true;
    active.continuous = true;
    active.interimResults = false;
    let receivedSpeech = false;
    active.onstart = () => {
      if (recognizer.current === active) setMic("listening");
    };
    active.onresult = event => {
      if (recognizer.current !== active) return;
      const transcript = Array.from(event.results).slice(event.resultIndex)
        .filter(result => result.isFinal)
        .map(result => result[0].transcript.trim())
        .filter(Boolean)
        .join(" ");
      if (transcript) {
        receivedSpeech = true;
        onTranscript(transcript);
      }
    };
    const finish = () => {
      if (recognizer.current !== active) return false;
      recognizer.current = null;
      setMic("idle");
      return true;
    };
    active.onend = () => {
      if (finish() && !receivedSpeech) setMessage(recognitionMessage("no-speech"));
    };
    active.onerror = event => {
      if (finish()) {
        if (active.processLocally && (event.error === "language-not-supported" || event.error === "service-not-allowed")) {
          localLanguage.current = null;
          setMessage("On-device dictation was unavailable. Try again to use the browser’s speech service.");
        } else {
          setMessage(recognitionMessage(event.error));
        }
      }
    };
    recognizer.current = active;
    setMic("starting");
    try {
      active.start();
    } catch {
      if (finish()) setMessage("Dictation could not start. Try again or type your answer.");
    }
  }

  function stopDictation() {
    const active = recognizer.current;
    if (!active || mic === "finishing") return;
    if (mic === "starting") {
      recognizer.current = null;
      active.abort();
      setMic("idle");
      return;
    }
    setMic("finishing");
    active.stop();
  }

  function stopReading() {
    cancelReading();
    setReading(false);
  }

  return { enabled, canRead, canDictate, reading, dictating, mic, message,
    toggle, readQuestion, beginDictation, stopDictation, stopReading };
}
