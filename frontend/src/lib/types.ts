// Mirrors the backend DTOs (backend/src/main/java/com/ridepool/**/..Dtos.java).

export type User = {
  id: string;
  tenantId: string;
  email: string;
  displayName: string;
  phone: string | null;
  upiId: string | null;
  /** Match, confirmation and fare emails. Sign-in codes are always sent. */
  emailNotifications: boolean;
};

export type SignInResponse = { accessToken: string; expiresIn: number; refreshToken: string; user: User };

export type TripStatus = "PENDING" | "MATCHED" | "CANCELLED" | "EXPIRED";

export type Trip = {
  id: string;
  originLabel: string | null;
  destLabel: string | null;
  departEarliest: string;
  departLatest: string;
  seats: number;
  bags: number;
  womenOnly: boolean;
  status: TripStatus;
  groupId: string | null;
  createdAt: string;
};

export type NewTrip = {
  originLat: number;
  originLng: number;
  originLabel: string;
  destLat: number;
  destLng: number;
  destLabel: string;
  departEarliest: string;
  departLatest: string;
  seats: number;
  bags: number;
  womenOnly: boolean;
};

export type GroupStatus = "OPEN" | "FORMING" | "LOCKED" | "BOOKED" | "COMPLETED" | "EXPIRED" | "CANCELLED";

export type GroupSummary = {
  id: string;
  status: GroupStatus;
  destLabel: string | null;
  windowStart: string;
  windowEnd: string;
  seatsTaken: number;
  capacity: number;
  confirmDeadline: string | null;
  departAt: string | null;
  matchScore: number | null;
};

export type Member = {
  userId: string;
  displayName: string;
  seats: number;
  bags: number;
  confirmed: boolean;
  phone: string | null;
  joinedAt: string;
};

export type GroupDetail = { group: GroupSummary; members: Member[] };

export type BlockedUser = { userId: string; displayName: string; blockedAt: string };

export type ReportReason = "HARASSMENT" | "UNSAFE_BEHAVIOUR" | "NO_SHOW" | "DID_NOT_PAY" | "FAKE_PROFILE" | "SPAM" | "OTHER";

export type ReportResult = { id: string | null; status: string; blocked: boolean; alreadyReported: boolean };

export type ChatMessage = {
  id: number;
  groupId: string;
  userId: string;
  displayName: string;
  body: string;
  createdAt: string;
};

export type FareShare = {
  userId: string;
  displayName: string;
  seats: number;
  amountPaise: number;
  payer: boolean;
  paid: boolean;
  paidAt: string | null;
};

export type Fare = {
  groupId: string;
  totalPaise: number;
  bookedAt: string;
  payer: { userId: string; displayName: string; upiId: string | null; phone: string | null };
  shares: FareShare[];
  myAmountPaise: number;
  myPayLink: string | null;
  settled: boolean;
  canCorrect: boolean;
};

export type Tenant = { id: string; slug: string; name: string; domains: string[] };
