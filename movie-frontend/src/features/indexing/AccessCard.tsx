import { KeyRound } from "lucide-react";
import { useState, useSyncExternalStore } from "react";
import { toast } from "sonner";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { Input } from "@/components/ui/input";
import { getIndexingToken, setIndexingToken, subscribeIndexingToken } from "@/lib/indexingToken";
import { useAppDispatch } from "@/store/hooks";
import { fetchIndexStatus } from "@/store/slices/indexSlice";

/** The backend protects /api/v1/index/** with INDEXING_ADMIN_TOKEN. The token lives in sessionStorage only. */
export function AccessCard() {
  const dispatch = useAppDispatch();
  const saved = useSyncExternalStore(subscribeIndexingToken, getIndexingToken, () => "");
  const [value, setValue] = useState("");

  function save() {
    setIndexingToken(value.trim());
    setValue("");
    toast.success("Indexing token saved for this browser session");
    void dispatch(fetchIndexStatus());
  }

  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <KeyRound className="size-4" aria-hidden /> Indexing access
        </CardTitle>
        <CardDescription>
          Indexing spends embedding quota, so the backend requires a token (INDEXING_ADMIN_TOKEN). It is kept only in this browser session.
        </CardDescription>
      </CardHeader>
      <CardContent>
        <form
          className="flex flex-col gap-3 sm:flex-row"
          onSubmit={(e) => {
            e.preventDefault();
            if (value.trim()) save();
          }}
        >
          <label htmlFor="indexing-token" className="sr-only">
            Indexing token
          </label>
          <Input
            id="indexing-token"
            type="password"
            autoComplete="off"
            placeholder={saved ? "Token saved - enter a new one to replace it" : "Indexing token"}
            value={value}
            onChange={(e) => setValue(e.target.value)}
          />
          <div className="flex gap-2">
            <Button type="submit" disabled={!value.trim()}>
              Save
            </Button>
            {saved ? (
              <Button
                type="button"
                variant="outline"
                onClick={() => {
                  setIndexingToken("");
                  toast.message("Indexing token removed");
                }}
              >
                Clear
              </Button>
            ) : null}
          </div>
        </form>
      </CardContent>
    </Card>
  );
}
