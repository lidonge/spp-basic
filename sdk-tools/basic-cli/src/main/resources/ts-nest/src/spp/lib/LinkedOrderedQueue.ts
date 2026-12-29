import { decimal, type Decimal } from "../../decimal";

type Link<T> = { value: T; prev?: Link<T>; next?: Link<T> };

// A transaction's ordered view of stored links. PostgreSQL owns member identity and
// uniqueness. Publish a new array after a change so rollback retains the old view.
export class LinkedOrderedQueue<T> {
  private head?: Link<T>;
  private tail?: Link<T>;
  private readonly members = new Map<string, Link<T>>();

  constructor(
    values: readonly T[] | null,
    private readonly key: (item: T) => string,
    private readonly order: (item: T) => string | Decimal | null,
    private readonly numeric: boolean,
  ) {
    // Stored links arrive in (sort key, insertion ordinal) order.
    for (const item of values ?? []) this.link(this.tail, item);
  }

  private link(prev: Link<T> | undefined, value: T) {
    const next = prev ? prev.next : this.head;
    const node = { prev, next, value };
    if (prev) prev.next = node;
    else this.head = node;
    if (next) next.prev = node;
    else this.tail = node;
    this.members.set(this.key(value), node);
  }

  private after(left: T, right: T) {
    const a = this.order(left), b = this.order(right);
    if (b === null) return false;
    if (a === null) return true;
    return this.numeric ? decimal(a).gt(decimal(b)) : String(a) > String(b);
  }

  insert(value: T) {
    let prev = this.tail;
    while (prev && this.after(prev.value, value)) prev = prev.prev;
    this.link(prev, value);
    return this.values();
  }

  remove(value: T) {
    const node = this.members.get(this.key(value));
    if (node) {
      if (node.prev) node.prev.next = node.next;
      else this.head = node.next;
      if (node.next) node.next.prev = node.prev;
      else this.tail = node.prev;
      this.members.delete(this.key(value));
    }
    return this.values();
  }

  values(): T[] {
    const result: T[] = [];
    for (let node = this.tail; node; node = node.prev) result.push(node.value);
    return result.reverse();
  }
}
