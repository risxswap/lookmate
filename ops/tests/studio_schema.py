"""Run against a newly initialized, isolated MySQL schema, using the local socket."""

import argparse
import subprocess


def check(database, socket, user):
    mysql = [
        "mysql", "--no-defaults", "--protocol=SOCKET", f"--socket={socket}",
        f"--user={user}", f"--database={database}", "--batch", "--skip-column-names",
    ]

    def run(sql, duplicate=None, violation=None):
        # Each connection owns one transaction. An expected SQL error closes it without commit.
        result = subprocess.run(
            mysql, input=f"START TRANSACTION;\n{sql}\nROLLBACK;\n",
            capture_output=True, text=True, check=False,
        )
        if violation:
            if not result.returncode or "ERROR 3819" not in result.stderr or violation not in result.stderr:
                raise AssertionError(f"Expected check {violation}, got {result.stderr!r}")
        elif duplicate is None:
            result.check_returncode()
        elif not result.returncode or "ERROR 1062" not in result.stderr or duplicate not in result.stderr:
            raise AssertionError(f"Expected duplicate {duplicate}, got {result.stderr!r}")
        return result.stdout.strip()

    if run("SELECT COUNT(*) FROM dress_category;") != "7":
        raise AssertionError("Expected seven initial dress categories")
    if run("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() "
           "AND table_name IN ('outfit_plan','outfit_plan_asset');") != "0":
        raise AssertionError("Outfit calendar tables must not exist")

    if run("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() "
           "AND table_name IN ('hairstyle_favorite','outfit_inspiration_favorite');") != "0":
        raise AssertionError("Catalog favorites must use one table")

    if run("""
        SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()
        AND table_name IN ('design_task','design_task_asset','design_result','design_result_item',
                           'design_result_hairstyle','outfit_ai_job','user_preference');
    """) != "0":
        raise AssertionError("Retired account and design tables must not exist")
    if run("""
        SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND (
            (table_name='user' AND column_name IN ('gender','birth_date','current_measurement_id','active_task_id'))
            OR (table_name='model_call' AND column_name IN ('owner_type','owner_id'))
            OR (table_name='design_favorite' AND column_name='result_id')
            OR (table_name='design_favorite' AND column_name IN ('target_type','target_id') AND is_nullable='YES')
            OR (column_name='person_id' AND column_default='0')
        );
    """) != "0":
        raise AssertionError("Unexpected account, design, or ownership columns")

    call = ("model_call(user_id,stage,group_id,shot_id,recognition_id,attempt_token,state,"
            "provider,model,created_at,updated_at)")
    run("INSERT INTO design_favorite(user_id,target_type,target_id,created_at,updated_at) "
        "VALUES(-1,'RESULT',1,NOW(3),NOW(3));", violation="chk_favorite_target")
    for invalid in ("'RECOGNIZE',1,NULL,1", "'PLAN',1,1,NULL", "'IMAGE',1,NULL,NULL"):
        run(f"INSERT INTO {call} VALUES(-1,{invalid},UUID(),'SENT','mock','mock',NOW(3),NOW(3));",
            violation="chk_call_owner")

    # Distinct people may use the same group name. History never occupies the current slot.
    # Group and shot IDs can collide numerically without affecting each other's favorites.
    fixtures = {
        "uk_call_token": (
            call,
            ["-1,'RECOGNIZE',NULL,NULL,1,'00000000-0000-4000-8000-000000000001','SENT','mock','mock'",
             "-1,'PLAN',1,NULL,NULL,'00000000-0000-4000-8000-000000000002','SENT','mock','mock'",
             "-1,'IMAGE',1,1,NULL,'00000000-0000-4000-8000-000000000003','SENT','mock','mock'"],
        ),
        "uk_measurement_current_person": (
            "body_measurement(user_id,person_id,record_kind,created_at,updated_at)",
            ["-1,1,'CURRENT'", "-1,2,'CURRENT'", "-1,1,'HISTORY'", "-1,1,'HISTORY'"],
        ),
        "uk_outfit_group_name": (
            "outfit_group(user_id,person_id,name,created_at,updated_at)",
            ["-1,1,'Work'", "-1,2,'Work'"],
        ),
        "uk_favorite_target": (
            "design_favorite(user_id,target_type,target_id,created_at,updated_at)",
            ["-1,'GROUP',1", "-1,'SHOT',1", "-2,'SHOT',1"],
        ),
        "uk_catalog_favorite": (
            "catalog_favorite(user_id,kind,catalog_key,display_snapshot,created_at,updated_at)",
            ["-1,'HAIR','A','{}'", "-1,'OUTFIT','A','{}'", "-2,'HAIR','A','{}'"],
        ),
        "uk_reference_slot": (
            "file_reference(user_id,file_id,owner_type,owner_id,role,position,created_at,updated_at)",
            ["-1,1,'SHOT',1,'INPUT',1", "-1,1,'SHOT',2,'INPUT',1"],
        ),
    }
    for key, (table, rows) in fixtures.items():
        statements = [
            f"INSERT INTO {table} VALUES ({values},UTC_TIMESTAMP(3),UTC_TIMESTAMP(3));"
            for values in rows
        ]
        run("\n".join(statements))
        run("\n".join(statements + [statements[0]]), duplicate=key)
        print(f"{key} OK")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--database", required=True)
    parser.add_argument("--socket", required=True)
    parser.add_argument("--user", required=True)
    check(**vars(parser.parse_args()))
