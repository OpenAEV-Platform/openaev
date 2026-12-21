# ADR-027: Background processing of STIX bundles

|  |                                                        |
| --- |--------------------------------------------------------|
| Status | Draft                                            |
| Related | https://github.com/OpenAEV-Platform/openaev/issues/10590 |

## 1. Context

The STIX bundle processing endpoint is a chokepoint for the OpenCTI Security Coverage functionality and future use cases: it processes the full bundle and does costly operations on a synchronous HTTP POST call.

A better architecture delegates the processing to background workers so that the API client transmitting the STIX bundle isn't stuck waiting for a response.

Additionally, the OpenCTI worker's own idiosyncrasies preclude the use of error codes for permanent errors because that would then cause a queue blockage: the worker would retry sending the problematic bundle indefinitely, even in the case where the error would never be solved. 

## 2. Decision drivers
- Reliability: an error processing a given STIX bundle should not impact the processing of other bundles.
- Resource handling: do not cause an indefinite retry for permanent errors
- 

## 3. Considered options

### Option A: always return 200 OK in response

Always return a 200 OK code in the response. This is what is currently set up, and does not work reliably as there would be cases for non-OK status codes based on errors during processing. 

**Pros**: no dev effort, most simplistic implementation
**Cons**: error cases where the queue is stuck

### Option B: background processing of STIX bundles

The endpoint is only set up to ack the transmission of a bundle and that it was successfully stored for later processing. A background worker picks up the stored bundles and processes them sequentially.

**Pros**: error domain limited to the most basic functions (transmission, storage). Resulting status codes would then fit the behaviour of the OpenCTI worker.
**Cons**: more complex architecture; background threading adding pressure on database resources.

## 4. Decision

We chose **Option B** because this is the only architecture that would eliminate most of the causes for a retry by the worker. Remaining causes are within the scope of the expected cases from the worker and would classify as transient.

## 5. Consequences
### Positive

No more queue blockages.

### Negative / trade-offs

More complex architecture: the introduction of background threads for processing STIX bundles implies adding controls for pacing, resource consumption, possible parallelism.

Adding temporary storage of the STIX bundle increases the storage footprint of the OpenAEV instance, especially given the fact that only a fraction of the bundle is actually parsed and handled by OpenAEV.

Synchronous clients will lose the ability to get information about the processing in the response of the POST call. Hooks specific to OpenCTI will not help third-party clients to follow the processing and possible errors that would arise. 

### Neutral

Clients will notice a quicker response from the endpoint.