-- The administrator can delete a user with everything of theirs (owner, 2026-12-23, D-41). Connections stay permanent
-- otherwise: the running backend (vc_app) still has no DELETE on them, and this function is the only way.
CREATE OR REPLACE FUNCTION "connections_immutable"() RETURNS trigger AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    -- Only while one of the two is being deleted by delete_app_user().
    IF current_setting('vaultchat.deleting_user', true) IN (OLD."user_a_id"::text, OLD."user_b_id"::text) THEN
      RETURN OLD;
    END IF;
    RAISE EXCEPTION 'connections are permanent and cannot be deleted';
  END IF;
  IF NEW."id" <> OLD."id" OR NEW."user_a_id" <> OLD."user_a_id" OR NEW."user_b_id" <> OLD."user_b_id"
     OR NEW."created_at" <> OLD."created_at" THEN
    RAISE EXCEPTION 'connections are permanent and cannot be changed';
  END IF;
  RETURN NEW;
END;
$$ LANGUAGE plpgsql;

-- Deletes the user, their connections and all that hangs on either. Everything not named here goes by ON DELETE CASCADE.
-- Runs with the rights of the schema's owner; vc_app may only call it (prisma/grants.sql). False: no such user.
CREATE FUNCTION "delete_app_user"(target uuid) RETURNS boolean
  LANGUAGE plpgsql SECURITY DEFINER SET search_path = public, pg_temp AS $$
DECLARE
  pairs uuid[];
BEGIN
  -- Nothing new can be attached to the user or their connections from here on.
  PERFORM 1 FROM "users" WHERE "id" = target FOR UPDATE;
  IF NOT FOUND THEN
    RETURN false;
  END IF;
  PERFORM 1 FROM "connections" WHERE target IN ("user_a_id", "user_b_id") FOR UPDATE;
  SELECT coalesce(array_agg("id"), '{}') INTO pairs FROM "connections" WHERE target IN ("user_a_id", "user_b_id");
  PERFORM set_config('vaultchat.deleting_user', target::text, true);
  DELETE FROM "conversations" WHERE "connection_id" = ANY (pairs);
  DELETE FROM "calls" WHERE "connection_id" = ANY (pairs);
  DELETE FROM "connections" WHERE "id" = ANY (pairs);
  DELETE FROM "users" WHERE "id" = target;
  PERFORM set_config('vaultchat.deleting_user', '', true);
  RETURN true;
END;
$$;
REVOKE ALL ON FUNCTION "delete_app_user"(uuid) FROM PUBLIC;
