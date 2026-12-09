"use client";

/**
 * Users — `/users` (FRONTEND_PLAN §7.11, MA only). Create user wizard with
 * 409 EMAIL_ALREADY_REGISTERED inline; no delete API exists — the page says
 * so explicitly (recorded gap §12 R2).
 */
import { useState } from "react";
import { useQuery, useMutation, useQueryClient } from "@tanstack/react-query";
import { listUsers, createUser } from "@/lib/queries";
import { PageHeader, ErrorBanner, EmptyState, Mono, relTime, Badge } from "@/components/pf";
import { Button, Card, Input, Label, Modal, Select, Table, Th, Td, Skeleton, toast } from "@/components/ui";
import { isApiError } from "@/lib/problems";
import type { AssignableRole, User } from "@/lib/types";

export default function UsersPage() {
  const qc = useQueryClient();
  const [open, setOpen] = useState(false);
  const { data, isLoading, error, refetch } = useQuery({
    queryKey: ["users"],
    queryFn: () => listUsers({ limit: 100 }),
    staleTime: 60_000,
  });

  return (
    <>
      <PageHeader
        title="Users"
        subtitle="People in your organization. Roles map 1:1 to the PRD §3.2 matrix."
        actions={<Button variant="green" onClick={() => setOpen(true)}>Invite user</Button>}
      />

      {isLoading && <Skeleton className="h-48 w-full" />}
      {error && <ErrorBanner error={error} onRetry={() => refetch()} />}
      {data && data.items.length === 0 && (
        <EmptyState title="No users" body="Invite your first teammate." />
      )}
      {data && data.items.length > 0 && (
        <Table>
          <thead>
            <tr>
              <Th>Email</Th>
              <Th>Role</Th>
              <Th>Created</Th>
            </tr>
          </thead>
          <tbody>
            {data.items.map((u: User) => (
              <tr key={u.id}>
                <Td>{u.email}</Td>
                <Td>
                  <Badge
                    tone={
                      u.role === "MERCHANT_ADMIN"
                        ? "green"
                        : u.role === "FINANCE_MANAGER"
                          ? "warning"
                          : u.role === "DEVELOPER"
                            ? "violet"
                            : "neutral"
                    }
                  >
                    {u.role}
                  </Badge>
                </Td>
                <Td><Mono>{relTime(u.created_at)}</Mono></Td>
              </tr>
            ))}
          </tbody>
        </Table>
      )}

      <Card className="mt-4 border-dashed">
        <p className="text-xs text-ink3">
          Note: the API currently has no user deactivation or password-reset endpoints —
          this is a recorded gap (FRONTEND_PLAN §12 R2), tracked for a future backend increment.
        </p>
      </Card>

      <InviteModal
        open={open}
        onClose={() => {
          setOpen(false);
          qc.invalidateQueries({ queryKey: ["users"] });
        }}
      />
    </>
  );
}

function InviteModal({ open, onClose }: { open: boolean; onClose: () => void }) {
  const [email, setEmail] = useState("");
  const [role, setRole] = useState<AssignableRole>("FINANCE_MANAGER");
  const [pw, setPw] = useState(genPw());
  const [emailError, setEmailError] = useState<string | null>(null);

  const mut = useMutation({
    mutationFn: () => createUser({ email, password: pw, role }),
    onSuccess: () => {
      toast(`${email} invited as ${role}`);
      onClose();
    },
    onError: (e) => {
      const api = isApiError(e) ? e : null;
      if (api?.code === "EMAIL_ALREADY_REGISTERED")
        setEmailError("This email is already registered.");
      else toast(api?.detail ?? (e as Error).message, { tone: "danger" });
    },
  });

  return (
    <Modal open={open} onClose={onClose} title="Invite user">
      <form
        className="space-y-4"
        onSubmit={(e) => {
          e.preventDefault();
          setEmailError(null);
          mut.mutate();
        }}
      >
        <div>
          <Label htmlFor="uemail">Email</Label>
          <Input
            id="uemail" type="email" required value={email}
            onChange={(e) => setEmail(e.target.value)}
            className={emailError ? "ring-2 ring-[#e5484d]/50" : ""}
          />
          {emailError && <p className="text-xs text-[#ff8589] mt-1.5">{emailError}</p>}
        </div>
        <div>
          <Label htmlFor="urole">Role</Label>
          <Select id="urole" value={role} onChange={(e) => setRole(e.target.value as AssignableRole)}>
            <option value="MERCHANT_ADMIN">MERCHANT_ADMIN — owns org, keys, rules</option>
            <option value="FINANCE_MANAGER">FINANCE_MANAGER — escrow, refunds, withdrawals</option>
            <option value="DEVELOPER">DEVELOPER — keys, webhooks, playground (no ledger)</option>
          </Select>
        </div>
        <div>
          <Label htmlFor="upw">Initial password (min 12 chars)</Label>
          <div className="flex gap-2">
            <Input id="upw" required minLength={12} value={pw} onChange={(e) => setPw(e.target.value)} />
            <Button type="button" variant="outline" onClick={() => setPw(genPw())}>
              Generate
            </Button>
          </div>
        </div>
        <Button type="submit" variant="green" className="w-full" disabled={mut.isPending}>
          {mut.isPending ? "Inviting…" : "Create user"}
        </Button>
      </form>
    </Modal>
  );
}

function genPw(): string {
  const abc = "abcdefghijkmnopqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789!@#$%^&*";
  let out = "";
  const rnd = crypto.getRandomValues(new Uint32Array(16));
  for (let i = 0; i < 16; i++) out += abc[rnd[i] % abc.length];
  return out;
}
