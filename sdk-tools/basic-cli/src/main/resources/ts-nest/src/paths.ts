import { Rejection } from "./problem";

/** The checked link of a participant path: the value itself, or the PARTICIPANT_MISSING rejection when it is empty. */
export function requireParticipant<T>(link: T | null | undefined): T {
  if (link === null || link === undefined) throw new Rejection("PARTICIPANT_MISSING");
  return link;
}
