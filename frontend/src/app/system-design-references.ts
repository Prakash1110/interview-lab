import type { DesignScenario } from "./client";

type DesignReference = {
  title: string;
  publisher: string;
  sourceUrl: string;
  image: { url: string; alt: string; license: string; licenseUrl: string };
  explanation: readonly { heading: string; text: string }[];
};

const shareAlike = { license: "CC BY-SA 4.0", licenseUrl: "https://creativecommons.org/licenses/by-sa/4.0/" };
const attribution = { license: "CC BY 4.0", licenseUrl: "https://creativecommons.org/licenses/by/4.0/" };

const inventory: DesignReference = {
  title: "Saga orchestration for order and inventory",
  publisher: "AWS Prescriptive Guidance",
  sourceUrl: "https://docs.aws.amazon.com/prescriptive-guidance/latest/cloud-design-patterns/saga-orchestration.html#high-level-architecture",
  image: {
    url: "https://docs.aws.amazon.com/images/prescriptive-guidance/latest/cloud-design-patterns/images/guide-img/48f618e4-d8ad-490f-982b-7b304dbf76c9/images/267dd73d-6035-48cf-a066-58b9ff5c1a39.png",
    alt: "AWS saga orchestrator coordinating order, inventory, and payment services, with compensating actions after a payment failure.",
    ...shareAlike,
  },
  explanation: [
    { heading: "Read the diagram", text: "The orchestrator records checkout progress and coordinates the Order, Inventory, and Payment services. If a later step fails, it requests compensating actions, such as releasing inventory that an earlier step reserved." },
    { heading: "Create the hold", text: "For a reservation service, POST /holds accepts a SKU, quantity, and retry key. The inventory database checks available stock, decrements it, and records the hold ID and expiry in one transaction. A hold is returned only after that transaction commits." },
    { heading: "Confirm, expire, or retry", text: "Confirm only an unexpired hold. The expiry worker changes HELD to EXPIRED and restores stock in the same transaction, so another worker cannot release it twice. If a request times out, use the same retry key to recover the recorded result." },
    { heading: "Scale hot items", text: "Route each SKU to an authoritative writer and measure lock waits and checkout latency. Rate limits protect the busiest SKU. Regional stock allocations can reduce write latency, with extra work to rebalance unused inventory safely." },
  ],
};

const bookings: DesignReference = {
  title: "Serverless lodging reservation system",
  publisher: "AWS Solutions",
  sourceUrl: "https://docs.aws.amazon.com/solutions/serverless-reservation-system-for-lodging-on-aws/#how-it-works",
  image: {
    url: "https://docs.aws.amazon.com/images/solutions/serverless-reservation-system-for-lodging-on-aws/images/serverless-reservation-system-for-lodging-on-aws-1.png",
    alt: "AWS lodging architecture separating property configuration, availability and shopping, and the booking write path.",
    ...shareAlike,
  },
  explanation: [
    { heading: "Separate search from booking", text: "The published design has a search path that gathers options and a separate booking service that records reservations. For meeting rooms, search by time and capacity before submitting a booking." },
    { heading: "Prevent double-booking", text: "Recheck availability when writing the reservation. Use a database constraint or serialize overlapping writes per room so two clients cannot confirm the same time." },
    { heading: "Handle changes safely", text: "Use a durable booking ID for cancellation and retries. Confirm the booking to the caller after commit, then publish notifications or calendar updates separately." },
  ],
};

const events: DesignReference = {
  title: "Event sourcing with an append-only history",
  publisher: "AWS Prescriptive Guidance",
  sourceUrl: "https://docs.aws.amazon.com/prescriptive-guidance/latest/cloud-design-patterns/event-sourcing-pattern.html#implementation",
  image: {
    url: "https://docs.aws.amazon.com/images/prescriptive-guidance/latest/cloud-design-patterns/images/guide-img/48f618e4-d8ad-490f-982b-7b304dbf76c9/images/d14f682b-8293-48cc-8b2a-fa434db550c0.png",
    alt: "AWS ride-booking example that stores events and feeds separate read views and consumers from the event history.",
    ...shareAlike,
  },
  explanation: [
    { heading: "Record the change", text: "The diagram uses ride events to illustrate a durable history. Give each event a stable identifier and append it to the history for its entity, such as a parcel or an account." },
    { heading: "Serve current state", text: "A consumer builds a read view from the events. Query that view for fast lookups, and retain the event history so you can rebuild it or investigate how a state was reached." },
    { heading: "Handle ordering and replay", text: "Apply events in the correct order for each entity and make consumers safe to rerun. A read view can lag, so decisions that require authoritative state need to check the write-side guarantees." },
  ],
};

const notifications: DesignReference = {
  title: "Publisher–Subscriber pattern",
  publisher: "Microsoft Azure Architecture Center",
  sourceUrl: "https://learn.microsoft.com/en-us/azure/architecture/patterns/publisher-subscriber#solution",
  image: {
    url: "https://learn.microsoft.com/en-us/azure/architecture/patterns/_images/publish-subscribe.png",
    alt: "A publisher sends an event to a broker, which routes copies through separate subscriber channels.",
    ...attribution,
  },
  explanation: [
    { heading: "Publish once", text: "The application sends an event to a broker. The broker routes a copy to each interested subscriber, such as email delivery, push notifications, or analytics." },
    { heading: "Process delivery independently", text: "Each delivery worker can scale at its own pace. Include a stable event ID and make repeated deliveries safe so a retry does not send a second notification." },
    { heading: "Recover failures", text: "Retry transient failures with backoff. Put messages that repeatedly fail in a dead-letter queue and monitor subscriber lag to catch slow delivery." },
  ],
};

const cache: DesignReference = {
  title: "Cache-Aside pattern",
  publisher: "Microsoft Azure Architecture Center",
  sourceUrl: "https://learn.microsoft.com/en-us/azure/architecture/patterns/cache-aside#solution",
  image: {
    url: "https://learn.microsoft.com/en-us/azure/architecture/patterns/_images/cache-aside-diagram.svg",
    alt: "An application reads from a cache, fetches an item from the data store on a miss, and puts the result in the cache.",
    ...attribution,
  },
  explanation: [
    { heading: "Serve the read path", text: "The application checks the cache first. On a miss, it reads the authoritative data store, fills the cache, and responds. A short-link service can use the short code as the lookup key." },
    { heading: "Handle updates and expiry", text: "Write changes to the data store, then invalidate the corresponding cached value. A time limit on cached entries bounds how long stale values can linger." },
    { heading: "Protect the data store", text: "Watch cache hit rate and database latency. A popular key expiring can send many reads to the database at once, so plan for bursts of cache misses." },
  ],
};

const chat: DesignReference = {
  title: "Serverless real-time chat",
  publisher: "Microsoft Learn",
  sourceUrl: "https://learn.microsoft.com/en-us/azure/azure-web-pubsub/tutorial-serverless-chat",
  image: {
    url: "https://learn.microsoft.com/en-us/azure/azure-web-pubsub/media/tutorial-serverless-chat/serverless-chat-data-flow.svg",
    alt: "Browsers obtain access from Azure Functions, connect to the chat service, and use room and message history backed by storage.",
    ...attribution,
  },
  explanation: [
    { heading: "Connect and authorize", text: "An authenticated HTTP endpoint issues a client access URL. The browser then opens a direct connection to the chat service for room and message traffic." },
    { heading: "Deliver and store messages", text: "The chat service distributes messages to room members and persists history. Keep the room ID and message ID so clients can retrieve missed messages after reconnecting." },
    { heading: "Review room boundaries", text: "Enforce room membership when clients join and send. Measure delivery lag and plan for busy rooms and many users reconnecting at once." },
  ],
};

const files: DesignReference = {
  title: "Valet Key pattern for file transfers",
  publisher: "Microsoft Azure Architecture Center",
  sourceUrl: "https://learn.microsoft.com/en-us/azure/architecture/patterns/valet-key#solution",
  image: {
    url: "https://learn.microsoft.com/en-us/azure/architecture/patterns/_images/valet-key-pattern.png",
    alt: "A client requests access, receives a temporary token from the application, and uses it to access storage directly.",
    ...attribution,
  },
  explanation: [
    { heading: "Authorize the transfer", text: "The application checks the caller and grants short-lived access to one object and operation. For an upload, the API can return a file ID and signed upload URL." },
    { heading: "Store the file directly", text: "The client sends bytes to object storage. Keep ownership and processing state in a metadata store, and verify the upload before marking it ready." },
    { heading: "Plan for retries", text: "Bind retries to the same upload ID, expire unused uploads, and validate files before serving them. Measure storage and transfer load separately from API load." },
  ],
};

const video: DesignReference = {
  title: "Video on Demand on AWS",
  publisher: "AWS Solutions",
  sourceUrl: "https://docs.aws.amazon.com/solutions/latest/video-on-demand-on-aws/architecture-overview.html#architecture-diagram",
  image: {
    url: "https://docs.aws.amazon.com/images/solutions/latest/video-on-demand-on-aws/images/video-on-demand-architecture.png",
    alt: "AWS video-on-demand pipeline with source storage, ingest and encoding workflows, output storage, and content delivery.",
    ...shareAlike,
  },
  explanation: [
    { heading: "Ingest and process", text: "Source files land in storage. A workflow starts encoding jobs that turn the source into playback renditions. Store video metadata and processing status so the client can check progress." },
    { heading: "Publish and play", text: "The workflow saves finished renditions in an output bucket. A content delivery network serves them near viewers, reducing repeated requests to storage." },
    { heading: "Control backlog", text: "Track job errors and age in the queue. Encoding and playback scale differently, so adjust workers for upload spikes and use cache metrics for playback load." },
  ],
};

const webWorker: DesignReference = {
  title: "Web–Queue–Worker architecture",
  publisher: "Microsoft Azure Architecture Center",
  sourceUrl: "https://learn.microsoft.com/en-us/azure/architecture/guide/architecture-styles/web-queue-worker",
  image: {
    url: "https://learn.microsoft.com/en-us/azure/architecture/guide/architecture-styles/images/web-queue-worker-logical.svg",
    alt: "A web front end uses a database and queues work for a background worker. A content delivery network serves static files.",
    ...attribution,
  },
  explanation: [
    { heading: "Separate fast requests from slow work", text: "The web tier handles user-facing requests. It places jobs that can run later in a queue, where workers process them and update the database." },
    { heading: "Choose what stays synchronous", text: "Keep checks the user needs immediately in the request path. For deferred work, give the client a way to check job status and make worker retries safe." },
    { heading: "Scale and recover", text: "Scale the web tier with request load and workers with queue age. The queue absorbs spikes while adding delivery latency that should be part of the design targets." },
  ],
};

const references = [
  { reference: inventory, terms: /\b(?:inventory|oversell\w*|flash sale|stock (?:hold|reserv\w*)|checkout saga|e[- ]commerce)\b/i },
  { reference: bookings, terms: /\b(?:(?:room|hotel|lodging|desk) (?:book\w*|reserv\w*)|book(?:ing)? (?:a )?(?:room|hotel|desk))\b/i },
  { reference: video, terms: /\b(?:video|transcod\w*|video on demand|media stream\w*)\b/i },
  { reference: chat, terms: /\b(?:chat|instant messaging|websocket\w*|collaborative (?:editor|editing|whiteboard))\b/i },
  { reference: events, terms: /\b(?:ledger|event sourcing|audit (?:log|trail)|parcel track\w*|shipment track\w*|delivery track\w*|ride[- ](?:booking|hailing))\b/i },
  { reference: notifications, terms: /\b(?:notifications?|publish[- ]subscribe|pub\/sub|fan[- ]?out|event bus|message broker)\b/i },
  { reference: files, terms: /\b(?:files?|object storage|file sharing|document upload|photo[- ]sharing|image uploads?)\b/i },
  { reference: cache, terms: /\b(?:cache|caching|url shorten\w*|short links?|link shorten\w*|redirect service)\b/i },
];

export function findDesignReference(design: Pick<DesignScenario, "title" | "brief">): {
  reference: DesignReference;
  fallback: boolean;
} {
  const match = references.find(({ terms }) => terms.test(design.title))
    ?? references.find(({ terms }) => terms.test(design.brief));
  return match
    ? { reference: match.reference, fallback: false }
    : { reference: webWorker, fallback: true };
}
