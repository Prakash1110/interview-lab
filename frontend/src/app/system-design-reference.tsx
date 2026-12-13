"use client";

import { BookOpen, ExternalLink } from "lucide-react";
import { useState } from "react";
import type { DesignScenario } from "./client";
import { findDesignReference } from "./system-design-references";

export function SystemDesignReference({ design }: { design: DesignScenario }) {
  const { reference, fallback } = findDesignReference(design);
  const [imageFailed, setImageFailed] = useState(false);

  return (
    <section className="card design-reference" aria-labelledby="design-reference-title">
      <div className="card-title">
        <span className="icon-tile"><BookOpen size={20} aria-hidden="true" /></span>
        <div>
          <h2 id="design-reference-title">Reference architecture and solution</h2>
          <p>Published by {reference.publisher}</p>
        </div>
      </div>
      <a className="design-reference-source" href={reference.sourceUrl} target="_blank" rel="noopener noreferrer">
        {reference.title} <ExternalLink size={14} aria-hidden="true" />
      </a>
      {fallback && <p className="notice design-reference-note">This published example illustrates a related design pattern you can adapt to your scenario.</p>}
      <figure className="design-reference-figure">
        {imageFailed ? (
          <div className="design-reference-image-fallback">
            <p>The diagram could not load.</p>
            <a href={reference.sourceUrl} target="_blank" rel="noopener noreferrer">View the diagram at {reference.publisher}</a>
          </div>
        ) : (
          // Load the publisher's original directly so the browser can omit the referrer.
          <img
            src={reference.image.url}
            alt={reference.image.alt}
            loading="lazy"
            decoding="async"
            referrerPolicy="no-referrer"
            onError={() => setImageFailed(true)}
          />
        )}
        <figcaption>
          {!imageFailed && <a href={reference.image.url} target="_blank" rel="noopener noreferrer">Open full-size diagram</a>}
          <a href={reference.image.licenseUrl} target="_blank" rel="noopener noreferrer">Image license · {reference.image.license}</a>
        </figcaption>
      </figure>
      <div className="design-reference-walkthrough">
        <h3>Solution walkthrough</h3>
        <div className="design-reference-steps">
          {reference.explanation.map(part => (
            <div key={part.heading}>
              <h4>{part.heading}</h4>
              <p>{part.text}</p>
            </div>
          ))}
        </div>
      </div>
    </section>
  );
}
