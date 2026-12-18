package cc.riskswap.lookmate.dao.mapper;

import cc.riskswap.lookmate.dao.entity.*;
import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface PersonProfileMapper {

    @Select("SELECT username FROM `user` WHERE id=#{user}")
    String username(Long user);

    @Select(
            """
            SELECT user_id,person_id,interests,styles,preferred_colors,avoided_colors,
              fits,hair_lengths,restrictions,dye_acceptance,perm_acceptance,grooming_effort,
              outfit_note,hair_note,restriction_note
            FROM person_preference WHERE user_id=#{user} AND person_id=#{person} AND profile_saved=1
            """)
    PreferenceRow preference(Long user, Long person);

    @Select(
            "SELECT EXISTS(SELECT 1 FROM person_preference WHERE user_id=#{user} AND person_id=#{person})")
    boolean hasPreferenceRow(Long user, Long person);

    @Insert(
            """
            INSERT INTO person_preference(user_id, person_id, interests, styles, preferred_colors,
                avoided_colors, fits, hair_lengths, restrictions, dye_acceptance, perm_acceptance,
                grooming_effort, outfit_note, hair_note, restriction_note, created_at, updated_at)
            VALUES (#{userId}, #{personId}, #{interests}, #{styles}, #{preferredColors},
                #{avoidedColors}, #{fits}, #{hairLengths}, #{restrictions}, #{dyeAcceptance},
                #{permAcceptance}, #{groomingEffort}, #{outfitNote}, #{hairNote}, #{restrictionNote},
                UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
            """)
    int createPreference(PreferenceRow row);

    @Update(
            """
            UPDATE person_preference
            SET profile_saved=1,interests=#{interests}, styles=#{styles}, preferred_colors=#{preferredColors},
                avoided_colors=#{avoidedColors}, fits=#{fits}, hair_lengths=#{hairLengths},
                restrictions=#{restrictions}, dye_acceptance=#{dyeAcceptance},
                perm_acceptance=#{permAcceptance}, grooming_effort=#{groomingEffort},
                outfit_note=#{outfitNote}, hair_note=#{hairNote}, restriction_note=#{restrictionNote},
                updated_at=UTC_TIMESTAMP(3)
            WHERE user_id=#{userId} AND person_id=#{personId}
            """)
    int updatePreference(PreferenceRow row);

    @Select(
            """
            SELECT * FROM body_measurement
            WHERE user_id=#{user} AND person_id=#{person} AND id=#{id} AND record_kind='HISTORY'
            """)
    MeasurementRow history(Long user, Long person, Long id);

    @Select(
            """
            SELECT * FROM body_measurement
            WHERE user_id=#{user} AND person_id=#{person} AND record_kind='HISTORY'
            ORDER BY created_at DESC, id DESC LIMIT #{limit} OFFSET #{offset}
            """)
    List<MeasurementRow> measurements(Long user, Long person, int limit, long offset);

    @Select(
            """
            SELECT COUNT(*) FROM body_measurement
            WHERE user_id=#{user} AND person_id=#{person} AND record_kind='HISTORY'
            """)
    long measurementCount(Long user, Long person);

    @Delete(
            """
            DELETE FROM body_measurement
            WHERE user_id=#{user} AND person_id=#{person} AND id=#{id} AND record_kind='HISTORY'
            """)
    int deleteMeasurement(Long user, Long person, Long id);

    @Insert(
            """
            INSERT INTO body_measurement(user_id, person_id, record_kind, height, weight, neck, chest,
                underbust, waist, abdomen, hip, shoulder, back_width, arm_length, upper_arm, forearm,
                wrist, front_waist_length, back_waist_length, inseam, outseam, thigh, knee, calf, ankle,
                head, left_foot_length, right_foot_length, left_foot_width, right_foot_width,
                created_at, updated_at)
            VALUES (#{userId}, #{personId}, #{recordKind}, #{height}, #{weight}, #{neck}, #{chest},
                #{underbust}, #{waist}, #{abdomen}, #{hip}, #{shoulder}, #{backWidth}, #{armLength},
                #{upperArm}, #{forearm}, #{wrist}, #{frontWaistLength}, #{backWaistLength}, #{inseam},
                #{outseam}, #{thigh}, #{knee}, #{calf}, #{ankle}, #{head}, #{leftFootLength},
                #{rightFootLength}, #{leftFootWidth}, #{rightFootWidth}, UTC_TIMESTAMP(3),
                UTC_TIMESTAMP(3))
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int createMeasurement(MeasurementRow row);

    @Select(
            """
            SELECT * FROM body_measurement
            WHERE user_id=#{user} AND person_id=#{person} AND record_kind='CURRENT'
            """)
    MeasurementRow currentMeasurement(Long user, Long person);

    @Update(
            """
            UPDATE body_measurement
            SET height=#{height}, weight=#{weight}, neck=#{neck}, chest=#{chest},
                underbust=#{underbust}, waist=#{waist}, abdomen=#{abdomen}, hip=#{hip},
                shoulder=#{shoulder}, back_width=#{backWidth}, arm_length=#{armLength},
                upper_arm=#{upperArm}, forearm=#{forearm}, wrist=#{wrist},
                front_waist_length=#{frontWaistLength}, back_waist_length=#{backWaistLength},
                inseam=#{inseam}, outseam=#{outseam}, thigh=#{thigh}, knee=#{knee}, calf=#{calf},
                ankle=#{ankle}, head=#{head}, left_foot_length=#{leftFootLength},
                right_foot_length=#{rightFootLength}, left_foot_width=#{leftFootWidth},
                right_foot_width=#{rightFootWidth}, updated_at=UTC_TIMESTAMP(3)
            WHERE user_id=#{userId} AND person_id=#{personId} AND id=#{id} AND record_kind='CURRENT'
            """)
    int updateCurrentMeasurement(MeasurementRow row);

    @Delete(
            """
            DELETE FROM body_measurement
            WHERE user_id=#{user} AND person_id=#{person} AND record_kind='CURRENT'
            """)
    int clearCurrentMeasurement(Long user, Long person);
}
